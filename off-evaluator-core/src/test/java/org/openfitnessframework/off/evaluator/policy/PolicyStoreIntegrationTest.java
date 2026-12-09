package org.openfitnessframework.off.evaluator.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.openfitnessframework.off.evaluator.policy.TestPolicies.ISSUER_A;
import static org.openfitnessframework.off.evaluator.policy.TestPolicies.ISSUER_B;
import static org.openfitnessframework.off.evaluator.policy.TestPolicies.POLICY;
import static org.openfitnessframework.off.evaluator.policy.TestPolicies.example;
import static org.openfitnessframework.off.evaluator.policy.TestPolicies.issuer;
import static org.openfitnessframework.off.evaluator.policy.TestPolicies.policy;
import static org.openfitnessframework.off.evaluator.policy.TestPolicies.sha256;
import static org.openfitnessframework.off.evaluator.policy.TestPolicies.utf8;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.Digest;
import org.postgresql.ds.PGSimpleDataSource;

/** The trust policy store against embedded PostgreSQL, migrated as by {@code ova migrate}. */
class PolicyStoreIntegrationTest {

  private static final String ORG_A = "org-a";
  private static final String ORG_B = "org-b";
  private static final String ALICE = "alice";
  private static final String BOB = "bob";
  private static final Instant T0 = Instant.parse("2026-12-09T10:00:00Z");
  private static final String EXAMPLE_ID = "https://city.example/policies/off";

  private static EmbeddedPostgres postgres;

  private DataSource database;
  private MutableClock clock;
  private PolicyStore store;

  @BeforeAll
  static void startPostgres() throws IOException {
    postgres = EmbeddedPostgres.start();
  }

  @AfterAll
  static void stopPostgres() throws IOException {
    postgres.close();
  }

  @BeforeEach
  void freshStore() {
    database = TestStore.freshDatabase(postgres);
    clock = new MutableClock(T0);
    store = new PolicyStore(database, clock, UUID::randomUUID);
  }

  private long versions() {
    return TestStore.count(database, "SELECT count(*) FROM policy_version");
  }

  private long records() {
    return TestStore.count(database, "SELECT count(*) FROM policy_change");
  }

  private PolicyVersion added(AddResult result) {
    assertThat(result).isInstanceOf(AddResult.Added.class);
    return ((AddResult.Added) result).version();
  }

  // --- Adding a version ---------------------------------------------------------------------

  @Test
  void ac1StoresTheExampleUnderOrganisationIdAndByteDigestWithOneRecord() {
    byte[] bytes = example();

    PolicyVersion version = added(store.add(ORG_A, bytes, PolicyKind.PUBLISHED, ALICE));

    assertThat(version.organisation()).isEqualTo(ORG_A);
    assertThat(version.policyId()).isEqualTo(EXAMPLE_ID);
    assertThat(version.version()).isEqualTo("3");
    assertThat(version.digest()).isEqualTo(sha256(bytes));
    assertThat(version.size()).isEqualTo(bytes.length);
    assertThat(version.kind()).isEqualTo(PolicyKind.PUBLISHED);
    assertThat(version.addedBy()).isEqualTo(ALICE);
    assertThat(version.addedAt()).isEqualTo(T0);
    assertThat(version.retired()).isFalse();
    assertThat(store.read(ORG_A, VersionRef.byDigest(EXAMPLE_ID, sha256(bytes))))
        .hasValueSatisfying(p -> assertThat(p.bytes()).isEqualTo(bytes));
    assertThat(versions()).isOne();
    assertThat(
            TestStore.count(
                database,
                "SELECT count(*) FROM policy_change WHERE action = 'published' AND sub = 'alice'"
                    + " AND changed_at = '2026-12-09T10:00:00Z'"))
        .isOne();
    assertThat(records()).isOne();
  }

  @Test
  void ac2IdenticalBytesAgainAddNothing() {
    PolicyVersion first = added(store.add(ORG_A, example(), PolicyKind.PUBLISHED, ALICE));
    clock.set(T0.plusSeconds(60));

    AddResult again = store.add(ORG_A, example(), PolicyKind.PUBLISHED, BOB);

    assertThat(again).isEqualTo(new AddResult.AlreadyStored(first));
    assertThat(versions()).isOne();
    assertThat(records()).isOne();
  }

  @Test
  void ac3OtherBytesWithTheSameVersionAreAConflictNamingTheStoredDigest() {
    byte[] bytes = example();
    store.add(ORG_A, bytes, PolicyKind.PUBLISHED, ALICE);
    byte[] compact = utf8(new String(bytes, StandardCharsets.UTF_8).replaceAll("\\s+", ""));
    byte[] trailingLineBreak = Arrays.copyOf(bytes, bytes.length + 1);
    trailingLineBreak[bytes.length] = '\n';

    for (byte[] other : List.of(compact, trailingLineBreak)) {
      assertThat(store.add(ORG_A, other, PolicyKind.PUBLISHED, ALICE))
          .isEqualTo(new AddResult.VersionConflict(EXAMPLE_ID, "3", sha256(bytes)));
    }
    assertThat(versions()).isOne();
    assertThat(records()).isOne();
  }

  @Test
  void ac4InvalidPoliciesAreRefusedWithAllViolations() {
    String valid = TestPolicies.policyJson(POLICY, "1", List.of(issuer(ISSUER_A)), "");
    assertThat(codes("{\"specVersion\":"))
        .extracting(PolicyViolation::code)
        .contains("JSON_SYNTAX");
    assertThat(codes(valid.replace("{\"specVersion\"", "{\"version\":\"1\",\"specVersion\"")))
        .extracting(PolicyViolation::code)
        .contains("DUPLICATE_MEMBER");
    assertThat(
            codes(
                "{\"specVersion\":\"0.3-draft\",\"type\":\"TrustPolicy\",\"id\":\""
                    + POLICY
                    + "\",\"version\":\"1\"}"))
        .containsExactly(new PolicyViolation("", "MISSING_MEMBER"));
    assertThat(codes(TestPolicies.policyJson(POLICY, "1", List.of(issuer(ISSUER_A)), ",\"x\":1")))
        .containsExactly(new PolicyViolation("/x", "UNKNOWN_MEMBER"));
    assertThat(codes(valid.replace("\"ES256\"", "\"RS256\"")))
        .containsExactly(
            new PolicyViolation("/trustedIssuers/0/keys/0/algorithm", "INVALID_ENUM_VALUE"));
    String withoutDefinitions =
        "{\"issuer\":\"" + ISSUER_A + "\",\"keys\":[" + TestPolicies.key(ISSUER_A + "#k1") + "]}";
    assertThat(codes(TestPolicies.policyJson(POLICY, "1", List.of(withoutDefinitions), "")))
        .containsExactly(new PolicyViolation("/trustedIssuers/0", "MISSING_MEMBER"));
    // all at once
    assertThat(
            codes(
                TestPolicies.policyJson(POLICY, "1", List.of(issuer(ISSUER_A)), ",\"x\":1")
                    .replace("\"ES256\"", "\"RS256\"")))
        .hasSize(2);
    assertThat(versions()).isZero();
    assertThat(records()).isZero();
  }

  private List<PolicyViolation> codes(String json) {
    AddResult result = store.add(ORG_A, utf8(json), PolicyKind.PUBLISHED, ALICE);
    assertThat(result).isInstanceOf(AddResult.InvalidPolicy.class);
    return ((AddResult.InvalidPolicy) result).violations();
  }

  @Test
  void ac5ExtensionsAreRefused() {
    assertThat(
            codes(
                TestPolicies.policyJson(
                    POLICY, "1", List.of(issuer(ISSUER_A)), ",\"requiredExtensions\":[\"E4\"]")))
        .extracting(PolicyViolation::code)
        .contains("UNSUPPORTED_EXTENSION");
    assertThat(
            codes(
                TestPolicies.policyJson(
                    POLICY, "1", List.of(issuer(ISSUER_A)), ",\"allowNoCredentialStatus\":true")))
        .extracting(PolicyViolation::code)
        .containsExactly("UNDECLARED_EXTENSION");
    assertThat(versions()).isZero();
  }

  @Test
  void ac6MoreThan16MibIsRefusedBeforeParsing() {
    byte[] tooLarge = new byte[StoreInput.MAX_POLICY_BYTES + 1];
    Arrays.fill(tooLarge, (byte) '[');

    assertThat(store.add(ORG_A, tooLarge, PolicyKind.PUBLISHED, ALICE))
        .isEqualTo(new AddResult.TooLarge(16_777_217, 16_777_216));
    byte[] atLimit = new byte[StoreInput.MAX_POLICY_BYTES];
    Arrays.fill(atLimit, (byte) ' ');
    assertThat(store.add(ORG_A, atLimit, PolicyKind.PUBLISHED, ALICE))
        .isInstanceOf(AddResult.InvalidPolicy.class);
    assertThat(versions()).isZero();
  }

  @Test
  void ac7OrganisationAndSubFollowTheRules() {
    String max = "o".repeat(255);
    String tooLong = "o".repeat(256);
    for (String[] input :
        new String[][] {
          {"", ALICE},
          {tooLong, ALICE},
          {ORG_A, ""},
          {ORG_A, tooLong},
          {ORG_A, "erased:x"},
          {ORG_A, "a\u0000b"},
          {"a\u0000b", ALICE}
        }) {
      assertThat(store.add(input[0], example(), PolicyKind.PUBLISHED, input[1]))
          .isInstanceOf(AddResult.InvalidInput.class);
    }
    assertThat(versions()).isZero();
    added(store.add(max, example(), PolicyKind.PUBLISHED, max));
    // 255 characters outside the BMP are 255 characters
    String emoji = "😀".repeat(255);
    added(store.add(emoji, example(), PolicyKind.PUBLISHED, emoji));
  }

  @Test
  void ac8GeneratedVersionsGetAGeneratedRecordAndTheSameRules() {
    PolicyVersion version = added(store.add(ORG_A, example(), PolicyKind.GENERATED, ALICE));

    assertThat(version.kind()).isEqualTo(PolicyKind.GENERATED);
    assertThat(
            TestStore.count(
                database,
                "SELECT count(*) FROM policy_change WHERE action = 'generated' AND sub = 'alice'"))
        .isOne();
    assertThat(store.add(ORG_A, example(), PolicyKind.GENERATED, ALICE))
        .isInstanceOf(AddResult.AlreadyStored.class);
    assertThat(store.add(ORG_A, utf8("{}"), PolicyKind.GENERATED, ALICE))
        .isInstanceOf(AddResult.InvalidPolicy.class);
  }

  @Test
  void ac9ConcurrentAdditionsAreSettledByTheDatabase() throws Exception {
    for (int round = 0; round < 5; round++) {
      String id = POLICY + "/" + round;
      List<AddResult> conflicting =
          concurrently(
              () ->
                  store.add(
                      ORG_A,
                      policy(id, "1", List.of(issuer(ISSUER_A)), ""),
                      PolicyKind.PUBLISHED,
                      ALICE),
              () ->
                  store.add(
                      ORG_A,
                      policy(id, "1", List.of(issuer(ISSUER_B)), ""),
                      PolicyKind.PUBLISHED,
                      BOB));
      assertThat(conflicting).filteredOn(r -> r instanceof AddResult.Added).hasSize(1);
      assertThat(conflicting).filteredOn(r -> r instanceof AddResult.VersionConflict).hasSize(1);

      byte[] same = policy(id, "2");
      List<AddResult> identical =
          concurrently(
              () -> store.add(ORG_A, same, PolicyKind.PUBLISHED, ALICE),
              () -> store.add(ORG_A, same, PolicyKind.PUBLISHED, BOB));
      assertThat(identical).filteredOn(r -> r instanceof AddResult.Added).hasSize(1);
      assertThat(identical).filteredOn(r -> r instanceof AddResult.AlreadyStored).hasSize(1);
    }
    assertThat(versions()).isEqualTo(10);
    assertThat(records()).isEqualTo(10);
  }

  private static <T> List<T> concurrently(Callable<T> first, Callable<T> second) throws Exception {
    CyclicBarrier barrier = new CyclicBarrier(2);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      List<Future<T>> futures = new ArrayList<>();
      for (Callable<T> task : List.of(first, second)) {
        futures.add(
            executor.submit(() -> {
              barrier.await();
              return task.call();
            }));
      }
      List<T> results = new ArrayList<>();
      for (Future<T> future : futures) {
        results.add(future.get());
      }
      return results;
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void ec2VersionsAndSubsAreComparedExactly() {
    added(store.add(ORG_A, policy("3"), PolicyKind.PUBLISHED, ALICE));
    added(store.add(ORG_A, policy("03"), PolicyKind.PUBLISHED, "Alice"));
    added(store.add(ORG_A, policy("v1"), PolicyKind.PUBLISHED, ALICE));
    added(store.add(ORG_A, policy("V1"), PolicyKind.PUBLISHED, ALICE));

    assertThat(store.list(ORG_A).getFirst().versions())
        .extracting(PolicyVersion::version, PolicyVersion::addedBy)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("3", ALICE),
            org.assertj.core.groups.Tuple.tuple("03", "Alice"),
            org.assertj.core.groups.Tuple.tuple("v1", ALICE),
            org.assertj.core.groups.Tuple.tuple("V1", ALICE));
  }

  // --- Organisations ------------------------------------------------------------------------

  @Test
  void ac10OrganisationsHaveTheirOwnVersions() {
    PolicyVersion a = added(store.add(ORG_A, example(), PolicyKind.PUBLISHED, ALICE));
    PolicyVersion b = added(store.add(ORG_B, example(), PolicyKind.PUBLISHED, BOB));

    assertThat(a.digest()).isEqualTo(b.digest());
    assertThat(records()).isEqualTo(2);
    assertThat(store.list(ORG_A))
        .singleElement()
        .satisfies(h -> assertThat(h.versions()).containsExactly(a));
    assertThat(store.list(ORG_B))
        .singleElement()
        .satisfies(h -> assertThat(h.versions()).containsExactly(b));
    // EC-1: retiring one leaves the other untouched
    store.retire(ORG_A, VersionRef.byVersion(EXAMPLE_ID, "3"), ALICE);
    assertThat(store.authorizedSet(ORG_A)).isEmpty();
    assertThat(store.authorizedSet(ORG_B)).hasSize(1);
  }

  @Test
  void ac11AnotherOrganisationsVersionIsNotFound() {
    PolicyVersion b = added(store.add(ORG_B, example(), PolicyKind.PUBLISHED, BOB));
    VersionRef byDigest = VersionRef.byDigest(EXAMPLE_ID, b.digest());
    VersionRef byVersion = VersionRef.byVersion(EXAMPLE_ID, "3");
    VersionRef nowhere = VersionRef.byVersion(EXAMPLE_ID, "999");

    for (VersionRef ref : List.of(byDigest, byVersion)) {
      assertThat(store.read(ORG_A, ref)).isEqualTo(store.read(ORG_A, nowhere)).isEmpty();
      assertThat(store.retire(ORG_A, ref, ALICE))
          .isEqualTo(store.retire(ORG_A, nowhere, ALICE))
          .isEqualTo(new RetireResult.NotFound());
      assertThat(store.diff(ORG_A, ref, example()))
          .isEqualTo(store.diff(ORG_A, nowhere, example()))
          .isEqualTo(new DiffResult.NotFound(DiffResult.Side.OLD));
    }
    assertThat(store.newest(ORG_A, EXAMPLE_ID)).isEmpty();
    assertThat(store.list(ORG_A)).isEmpty();
    assertThat(store.read(ORG_B, byDigest)).isPresent();
    assertThat(store.read(ORG_B, byDigest).orElseThrow().version().retired()).isFalse();
  }

  // --- Reading ------------------------------------------------------------------------------

  @Test
  void ac12ListsPoliciesWithVersionsInPublicationOrder() {
    PolicyVersion p1 = added(store.add(ORG_A, policy("3"), PolicyKind.PUBLISHED, ALICE));
    clock.set(T0.plusSeconds(1));
    PolicyVersion other =
        added(store.add(ORG_A, policy(POLICY + "/other", "1"), PolicyKind.GENERATED, BOB));
    clock.set(T0.plusSeconds(2));
    PolicyVersion p2 = added(store.add(ORG_A, policy("10"), PolicyKind.PUBLISHED, BOB));
    clock.set(T0.plusSeconds(3));
    store.retire(ORG_A, VersionRef.byVersion(POLICY, "3"), BOB);

    List<PolicyHistory> list = store.list(ORG_A);

    assertThat(list).extracting(PolicyHistory::policyId).containsExactly(POLICY, POLICY + "/other");
    List<PolicyVersion> versions = list.getFirst().versions();
    assertThat(versions).extracting(PolicyVersion::version).containsExactly("3", "10");
    PolicyVersion retired = versions.getFirst();
    assertThat(retired.digest()).isEqualTo(p1.digest());
    assertThat(retired.size()).isEqualTo(p1.size());
    assertThat(retired.addedAt()).isEqualTo(T0);
    assertThat(retired.addedBy()).isEqualTo(ALICE);
    assertThat(retired.retirement()).isEqualTo(new Retirement(T0.plusSeconds(3), BOB));
    assertThat(versions.get(1)).isEqualTo(p2);
    assertThat(list.get(1).versions()).containsExactly(other);
    assertThat(other.kind()).isEqualTo(PolicyKind.GENERATED);
  }

  @Test
  void ac13ReadsTheExactBytesByDigestOrVersion() {
    byte[] bytes = example();
    store.add(ORG_A, bytes, PolicyKind.PUBLISHED, ALICE);

    StoredPolicy byDigest =
        store.read(ORG_A, VersionRef.byDigest(EXAMPLE_ID, sha256(bytes))).orElseThrow();
    StoredPolicy byVersion = store.read(ORG_A, VersionRef.byVersion(EXAMPLE_ID, "3")).orElseThrow();

    assertThat(byDigest.bytes()).isEqualTo(bytes);
    assertThat(byVersion).isEqualTo(byDigest).hasSameHashCodeAs(byDigest);
    assertThat(byVersion.toString()).doesNotContain("validator.example");
    assertThat(store.read(ORG_A, VersionRef.byVersion(EXAMPLE_ID, "03"))).isEmpty();
  }

  @Test
  void ac14NewestIsTheNewestNotRetiredInPublicationOrder() {
    for (String version : List.of("3", "10", "4")) {
      store.add(ORG_A, policy(version), PolicyKind.PUBLISHED, ALICE);
    }

    assertThat(store.newest(ORG_A, POLICY)).map(PolicyVersion::version).hasValue("4");
    store.retire(ORG_A, VersionRef.byVersion(POLICY, "4"), ALICE);
    assertThat(store.newest(ORG_A, POLICY)).map(PolicyVersion::version).hasValue("10");
    store.retire(ORG_A, VersionRef.byVersion(POLICY, "10"), ALICE);
    store.retire(ORG_A, VersionRef.byVersion(POLICY, "3"), ALICE);
    assertThat(store.newest(ORG_A, POLICY)).isEmpty();
    assertThat(store.newest(ORG_A, POLICY + "/unknown")).isEmpty();
  }

  @Test
  void ac15AuthorizedSetHoldsEveryVersionNotRetired() {
    assertThat(store.authorizedSet(ORG_A)).isEmpty();
    PolicyVersion v1 = added(store.add(ORG_A, policy("1"), PolicyKind.PUBLISHED, ALICE));
    PolicyVersion v2 = added(store.add(ORG_A, policy("2"), PolicyKind.PUBLISHED, ALICE));
    PolicyVersion o =
        added(store.add(ORG_A, policy(POLICY + "/o", "1"), PolicyKind.GENERATED, ALICE));
    store.add(ORG_B, policy("9"), PolicyKind.PUBLISHED, BOB);

    store.retire(ORG_A, VersionRef.byVersion(POLICY, "1"), ALICE);

    assertThat(store.authorizedSet(ORG_A)).containsExactlyInAnyOrder(ref(v2), ref(o));
    assertThat(store.authorizedSet(ORG_A)).doesNotContain(ref(v1));
    // EC-5: all retired → empty
    store.retire(ORG_A, VersionRef.byVersion(POLICY, "2"), ALICE);
    store.retire(ORG_A, VersionRef.byDigest(POLICY + "/o", o.digest()), ALICE);
    assertThat(store.authorizedSet(ORG_A)).isEmpty();
  }

  private static ArtifactRef ref(PolicyVersion version) {
    return new ArtifactRef(version.policyId(), new Digest(Digest.SHA_256, version.digest()));
  }

  // --- Retiring -----------------------------------------------------------------------------

  @Test
  void ac16RetiringLeavesTheAuthorizedSetAndKeepsBytesAndDigest() {
    byte[] bytes = example();
    PolicyVersion version = added(store.add(ORG_A, bytes, PolicyKind.PUBLISHED, ALICE));
    clock.set(T0.plusSeconds(30));

    RetireResult result =
        store.retire(ORG_A, VersionRef.byDigest(EXAMPLE_ID, version.digest()), BOB);

    assertThat(result).isInstanceOf(RetireResult.Retired.class);
    PolicyVersion retired = ((RetireResult.Retired) result).version();
    assertThat(retired.retirement()).isEqualTo(new Retirement(T0.plusSeconds(30), BOB));
    assertThat(retired.digest()).isEqualTo(version.digest());
    assertThat(store.authorizedSet(ORG_A)).isEmpty();
    StoredPolicy read = store.read(ORG_A, VersionRef.byVersion(EXAMPLE_ID, "3")).orElseThrow();
    assertThat(read.bytes()).isEqualTo(bytes);
    assertThat(read.version()).isEqualTo(retired);
    assertThat(store.list(ORG_A).getFirst().versions()).containsExactly(retired);
    assertThat(
            TestStore.count(
                database,
                "SELECT count(*) FROM policy_change WHERE action = 'retired' AND sub = 'bob'"))
        .isOne();
    assertThat(records()).isEqualTo(2);
  }

  @Test
  void ac17RetiringAgainChangesNothing() {
    store.add(ORG_A, example(), PolicyKind.PUBLISHED, ALICE);
    RetireResult first = store.retire(ORG_A, VersionRef.byVersion(EXAMPLE_ID, "3"), ALICE);
    clock.set(T0.plusSeconds(60));

    RetireResult second = store.retire(ORG_A, VersionRef.byVersion(EXAMPLE_ID, "3"), BOB);

    assertThat(second)
        .isEqualTo(new RetireResult.AlreadyRetired(((RetireResult.Retired) first).version()));
    assertThat(records()).isEqualTo(2);
  }

  @Test
  void ac18RetiredBytesCannotBeAddedAgain() {
    store.add(ORG_A, example(), PolicyKind.PUBLISHED, ALICE);
    store.retire(ORG_A, VersionRef.byVersion(EXAMPLE_ID, "3"), ALICE);

    assertThat(store.add(ORG_A, example(), PolicyKind.PUBLISHED, BOB))
        .isInstanceOf(AddResult.RetiredVersion.class);
    assertThat(store.add(ORG_A, example(), PolicyKind.GENERATED, BOB))
        .isInstanceOf(AddResult.RetiredVersion.class);
    assertThat(versions()).isOne();
    assertThat(records()).isEqualTo(2);
  }

  @Test
  void retiringNeedsAValidSub() {
    store.add(ORG_A, example(), PolicyKind.PUBLISHED, ALICE);

    assertThat(store.retire(ORG_A, VersionRef.byVersion(EXAMPLE_ID, "3"), "erased:1"))
        .isInstanceOf(RetireResult.InvalidInput.class);
    assertThat(store.authorizedSet(ORG_A)).hasSize(1);
  }

  @Test
  void ac19ARetirementIsSeenByEveryInstanceSharingTheDatabase() {
    PolicyStore other = new PolicyStore(database, Clock.systemUTC(), UUID::randomUUID);
    PolicyVersion version = added(store.add(ORG_A, example(), PolicyKind.PUBLISHED, ALICE));
    java.util.Set<ArtifactRef> before = other.authorizedSet(ORG_A);

    other.retire(ORG_A, VersionRef.byDigest(EXAMPLE_ID, version.digest()), BOB);

    // EC-6: a set read before stays as it was
    assertThat(before).containsExactly(ref(version));
    assertThat(store.authorizedSet(ORG_A)).isEmpty();
    assertThat(other.authorizedSet(ORG_A)).isEmpty();
  }

  @Test
  void ac20ARetirementIsNeverHalfDone() {
    store.add(ORG_A, example(), PolicyKind.PUBLISHED, ALICE);
    failInsertsOf("retired");

    assertThatThrownBy(() -> store.retire(ORG_A, VersionRef.byVersion(EXAMPLE_ID, "3"), BOB))
        .isInstanceOf(StoreUnavailableException.class)
        .hasMessage("the policy store is unavailable (SQL state P0001)")
        .hasNoCause();

    assertThat(store.authorizedSet(ORG_A)).hasSize(1);
    assertThat(TestStore.count(database, "SELECT count(*) FROM policy_version WHERE retired"))
        .isZero();
    assertThat(records()).isOne();
  }

  @Test
  void ec7AVersionIsNeverStoredWithoutItsRecord() {
    failInsertsOf("published");

    assertThatThrownBy(() -> store.add(ORG_A, example(), PolicyKind.PUBLISHED, ALICE))
        .isInstanceOf(StoreUnavailableException.class)
        .hasMessageNotContaining(ALICE)
        .hasNoCause();

    assertThat(versions()).isZero();
    assertThat(records()).isZero();
  }

  private void failInsertsOf(String action) {
    TestStore.execute(
        database,
        "CREATE FUNCTION fail_change() RETURNS trigger AS $$ BEGIN"
            + " IF NEW.action = '"
            + action
            + "' THEN RAISE EXCEPTION 'test failure'; END IF; RETURN NEW; END $$"
            + " LANGUAGE plpgsql");
    TestStore.execute(
        database,
        "CREATE TRIGGER fail_change BEFORE INSERT ON policy_change"
            + " FOR EACH ROW EXECUTE FUNCTION fail_change()");
  }

  @Test
  void ec7AnUnreachableDatabaseIsStoreUnavailable() throws IOException {
    PGSimpleDataSource unreachable = new PGSimpleDataSource();
    try (ServerSocket socket = new ServerSocket(0)) {
      unreachable.setURL("jdbc:postgresql://127.0.0.1:" + socket.getLocalPort() + "/ova");
    }
    PolicyStore down = new PolicyStore(unreachable, clock, UUID::randomUUID);
    VersionRef ref = VersionRef.byVersion(EXAMPLE_ID, "3");

    List<Runnable> calls =
        List.of(
            () -> down.add(ORG_A, example(), PolicyKind.PUBLISHED, ALICE),
            () -> down.list(ORG_A),
            () -> down.read(ORG_A, ref),
            () -> down.newest(ORG_A, EXAMPLE_ID),
            () -> down.authorizedSet(ORG_A),
            () -> down.retire(ORG_A, ref, ALICE),
            () -> down.pseudonymise(ALICE));
    for (Runnable call : calls) {
      assertThatThrownBy(call::run)
          .isInstanceOf(StoreUnavailableException.class)
          .satisfies(
              e -> assertThat(((StoreUnavailableException) e).sqlState()).isEqualTo("08001"));
    }
  }

  // --- Diff through the store ---------------------------------------------------------------

  @Test
  void diffsStoredVersionsAndCandidates() {
    store.add(ORG_A, policy("1"), PolicyKind.PUBLISHED, ALICE);
    store.add(
        ORG_A,
        policy(POLICY, "2", List.of(issuer(ISSUER_A), issuer(ISSUER_B)), ""),
        PolicyKind.PUBLISHED,
        ALICE);
    store.retire(ORG_A, VersionRef.byVersion(POLICY, "1"), ALICE);
    VersionRef one = VersionRef.byVersion(POLICY, "1");
    VersionRef two = VersionRef.byVersion(POLICY, "2");

    DiffResult stored = store.diff(ORG_A, one, two);

    assertThat(stored).isInstanceOf(DiffResult.Compared.class);
    assertThat(((DiffResult.Compared) stored).diff().changes())
        .extracting(PolicyChange::location, PolicyChange::kind)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("version", ChangeKind.CHANGED),
            org.assertj.core.groups.Tuple.tuple(
                "trustedIssuers[\"" + ISSUER_B + "\"]", ChangeKind.ADDED));
    assertThat(store.diff(ORG_A, one, VersionRef.byVersion(POLICY, "3")))
        .isEqualTo(new DiffResult.NotFound(DiffResult.Side.NEW));
    assertThat(store.diff(ORG_A, VersionRef.byVersion(POLICY, "3"), two))
        .isEqualTo(new DiffResult.NotFound(DiffResult.Side.OLD));
    // AC-25: an invalid candidate gives its violations
    assertThat(store.diff(ORG_A, two, utf8("{}")))
        .isInstanceOf(DiffResult.InvalidPolicy.class)
        .extracting(r -> ((DiffResult.InvalidPolicy) r).side())
        .isEqualTo(DiffResult.Side.NEW);
    assertThat(
            store.diff(ORG_A, two, withIssuers("2", List.of(issuer(ISSUER_A), issuer(ISSUER_B)))))
        .isInstanceOf(DiffResult.Compared.class);
  }

  private static byte[] withIssuers(String version, List<String> issuers) {
    return TestPolicies.policy(POLICY, version, issuers, "");
  }

  // --- Pseudonymising -----------------------------------------------------------------------

  @Test
  void ac27PseudonymisesASubInEveryOrganisationWithOnePseudonym() {
    UUID uuid = UUID.fromString("0b9f5a52-8c1e-4f43-9d0e-3c0a3b8e1d11");
    PolicyStore fixed = new PolicyStore(database, clock, () -> uuid);
    PolicyVersion a = added(fixed.add(ORG_A, policy("1"), PolicyKind.PUBLISHED, ALICE));
    fixed.add(ORG_A, policy("2"), PolicyKind.PUBLISHED, BOB);
    fixed.retire(ORG_A, VersionRef.byVersion(POLICY, "2"), ALICE);
    fixed.add(ORG_B, policy("1"), PolicyKind.GENERATED, ALICE);
    fixed.add(ORG_B, policy("3"), PolicyKind.PUBLISHED, "Alice");

    Pseudonymisation result = fixed.pseudonymise(ALICE);

    String pseudonym = "erased:" + uuid;
    assertThat(result).isEqualTo(new Pseudonymisation(pseudonym, 3, 2));
    assertThat(result.pseudonymIfChanged()).hasValue(pseudonym);
    assertThat(TestStore.count(database, "SELECT count(*) FROM policy_change WHERE sub = 'alice'"))
        .isZero();
    assertThat(
            TestStore.count(
                database, "SELECT count(*) FROM policy_change WHERE sub = '" + pseudonym + "'"))
        .isEqualTo(3);
    // EC-9: other case is another sub
    assertThat(TestStore.count(database, "SELECT count(*) FROM policy_change WHERE sub = 'Alice'"))
        .isOne();
    PolicyVersion after =
        fixed.read(ORG_A, VersionRef.byVersion(POLICY, "1")).orElseThrow().version();
    assertThat(after.digest()).isEqualTo(a.digest());
    assertThat(after.addedBy()).isEqualTo(pseudonym);
    assertThat(
            fixed
                .read(ORG_A, VersionRef.byVersion(POLICY, "2"))
                .orElseThrow()
                .version()
                .retirement())
        .isEqualTo(new Retirement(T0, pseudonym));
    assertThat(fixed.authorizedSet(ORG_A)).hasSize(1);
  }

  @Test
  void ac29AndEc8AnUnknownSubChangesNothing() {
    store.add(ORG_A, policy("1"), PolicyKind.PUBLISHED, ALICE);
    store.pseudonymise(ALICE);

    Pseudonymisation second = store.pseudonymise(ALICE);

    assertThat(second).isEqualTo(new Pseudonymisation(null, 0, 0));
    assertThat(second.pseudonymIfChanged()).isEmpty();
    assertThatThrownBy(() -> store.pseudonymise("erased:x"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void ac32ANewActionOfAPseudonymisedSubCarriesTheSub() {
    store.add(ORG_A, policy("1"), PolicyKind.PUBLISHED, ALICE);
    String pseudonym = store.pseudonymise(ALICE).pseudonym();

    store.add(ORG_A, policy("2"), PolicyKind.PUBLISHED, ALICE);
    store.retire(ORG_A, VersionRef.byVersion(POLICY, "1"), ALICE);

    List<PolicyVersion> versions = store.list(ORG_A).getFirst().versions();
    assertThat(versions.get(0).addedBy()).isEqualTo(pseudonym);
    assertThat(versions.get(0).retirement()).isEqualTo(new Retirement(T0, ALICE));
    assertThat(versions.get(1).addedBy()).isEqualTo(ALICE);
  }

  /** A clock tests set explicitly. */
  static final class MutableClock extends Clock {
    private volatile Instant now;

    MutableClock(Instant now) {
      this.now = now;
    }

    void set(Instant instant) {
      now = instant;
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}
