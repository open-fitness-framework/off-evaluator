package org.openfitnessframework.off.evaluator.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.openfitnessframework.off.evaluator.policy.TestPolicies.policy;
import static org.openfitnessframework.off.evaluator.policy.TestPolicies.sha256;
import static org.openfitnessframework.off.evaluator.policy.TestPolicies.utf8;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.net.ServerSocket;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;

/** PROJ-5's lookups by digest, paged lists and diffs by digest, against embedded PostgreSQL. */
class PolicyLookupIntegrationTest {

  private static final String ORG_A = "org-a";
  private static final String ORG_B = "org-b";
  private static final String ALICE = "alice";
  private static final String X = "https://x.example/";

  private static EmbeddedPostgres postgres;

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
    DataSource database = TestStore.freshDatabase(postgres);
    store =
        new PolicyStore(
            database,
            new PolicyStoreIntegrationTest.MutableClock(Instant.parse("2026-12-09T10:00:00Z")),
            UUID::randomUUID);
  }

  private String add(String organisation, byte[] bytes) {
    AddResult result = store.add(organisation, bytes, PolicyKind.PUBLISHED, ALICE);
    assertThat(result).isInstanceOf(AddResult.Added.class);
    return ((AddResult.Added) result).version().digest();
  }

  @Test
  void findsAVersionByDigestWithinItsOrganisationOnly() {
    byte[] bytes = policy("https://a.example/p", "1");
    String digest = add(ORG_A, bytes);

    assertThat(store.versionByDigest(ORG_A, digest))
        .hasValueSatisfying(v -> {
          assertThat(v.policyId()).isEqualTo("https://a.example/p");
          assertThat(v.version()).isEqualTo("1");
        });
    assertThat(store.readByDigest(ORG_A, digest))
        .hasValueSatisfying(p -> assertThat(p.bytes()).isEqualTo(bytes));
    assertThat(store.versionByDigest(ORG_B, digest)).isEmpty();
    assertThat(store.readByDigest(ORG_B, digest)).isEmpty();
    assertThat(store.versionByDigest(ORG_A, sha256("unknown"))).isEmpty();
    assertThat(store.readByDigest(ORG_A, sha256("unknown"))).isEmpty();
  }

  @Test
  void listsOnePolicyPerIdInByteOrderWithNewestAndCount() {
    String b1 = add(ORG_A, policy(X + "b", "1"));
    String b2 = add(ORG_A, policy(X + "b", "2"));
    add(ORG_A, policy(X + "a", "1"));
    String z = add(ORG_A, policy(X + "Z", "x"));
    String odd = add(ORG_A, policy(X + "c#?&", "1"));
    add(ORG_B, policy(X + "0-other", "1"));
    store.retireByDigest(ORG_A, b2, ALICE);
    store.retireByDigest(ORG_A, odd, ALICE);

    Page<PolicySummary, String> first = store.policies(ORG_A, null, 2);
    assertThat(first.items()).extracting(PolicySummary::policyId).containsExactly(X + "Z", X + "a");
    assertThat(first.items().getFirst().newestIfAny()).hasValue(new PolicySummary.Newest("x", z));
    assertThat(first.next()).isEqualTo(X + "a");

    Page<PolicySummary, String> second = store.policies(ORG_A, first.next(), 2);
    assertThat(second.items())
        .extracting(PolicySummary::policyId)
        .containsExactly(X + "b", X + "c#?&");
    PolicySummary b = second.items().getFirst();
    assertThat(b.versionCount()).isEqualTo(2);
    assertThat(b.newest()).isEqualTo(new PolicySummary.Newest("1", b1));
    assertThat(second.items().get(1).newestIfAny()).isEmpty();
    assertThat(second.items().get(1).versionCount()).isEqualTo(1);
    assertThat(second.nextIfAny()).isEmpty();

    assertThat(store.policies(ORG_A, X + "c#?&", 10).items()).isEmpty();
    assertThat(store.policies("org-none", null, 10).items()).isEmpty();
  }

  @Test
  void listsVersionsNewestFirstAndEachOnceAcrossPages() {
    List<String> digests = new ArrayList<>();
    for (String version : List.of("10", "2", "3", "1", "5")) {
      digests.add(add(ORG_A, policy(X + "p", version)));
    }
    add(ORG_A, policy(X + "q", "1"));

    Page<PolicyVersion, Long> first = store.versions(ORG_A, X + "p", null, null, 2);
    assertThat(first.items()).extracting(PolicyVersion::version).containsExactly("5", "1");
    assertThat(first.next()).isNotNull();

    // published and retired in between: neither shifts the pages
    add(ORG_A, policy(X + "p", "6"));
    store.retireByDigest(ORG_A, digests.get(2), ALICE);

    List<String> seen = new ArrayList<>();
    first.items().forEach(v -> seen.add(v.version()));
    Long next = first.next();
    while (next != null) {
      Page<PolicyVersion, Long> page = store.versions(ORG_A, X + "p", null, next, 2);
      page.items().forEach(v -> seen.add(v.version()));
      next = page.next();
    }
    assertThat(seen).containsExactly("5", "1", "3", "2", "10");

    assertThat(store.versions(ORG_A, X + "p", "3", null, 10).items())
        .singleElement()
        .satisfies(v -> assertThat(v.retired()).isTrue());
    assertThat(store.versions(ORG_A, X + "p", "nope", null, 10).items()).isEmpty();
    assertThat(store.versions(ORG_A, X + "unknown", null, null, 10).items()).isEmpty();
    assertThat(store.versions(ORG_B, X + "p", null, null, 10).items()).isEmpty();
  }

  @Test
  void refusesLimitsBelowOne() {
    assertThatThrownBy(() -> store.policies(ORG_A, null, 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> store.versions(ORG_A, X + "p", null, null, 0))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void retiresByDigestOnceAndOnlyInItsOrganisation() {
    String digest = add(ORG_A, policy(X + "p", "1"));

    assertThat(store.retireByDigest(ORG_B, digest, ALICE))
        .isInstanceOf(RetireResult.NotFound.class);
    assertThat(store.retireByDigest(ORG_A, sha256("x"), ALICE))
        .isInstanceOf(RetireResult.NotFound.class);
    assertThat(store.retireByDigest(ORG_A, digest, "erased:x"))
        .isInstanceOf(RetireResult.InvalidInput.class);
    RetireResult first = store.retireByDigest(ORG_A, digest, ALICE);
    assertThat(first).isInstanceOf(RetireResult.Retired.class);
    assertThat(((RetireResult.Retired) first).version().retirement())
        .isNotNull()
        .satisfies(r -> assertThat(r.sub()).isEqualTo(ALICE));
    assertThat(store.retireByDigest(ORG_A, digest, ALICE))
        .isInstanceOf(RetireResult.AlreadyRetired.class);
  }

  @Test
  void diffsByDigest() {
    String one = add(ORG_A, policy(X + "p", "1"));
    String two = add(ORG_A, policy(X + "p", "2"));
    String other = add(ORG_B, policy(X + "p", "3"));

    DiffResult stored = store.diffByDigest(ORG_A, one, two);
    assertThat(stored).isInstanceOf(DiffResult.Compared.class);
    assertThat(((DiffResult.Compared) stored).diff().changes())
        .extracting(PolicyChange::location)
        .containsExactly("version");
    assertThat(store.diffByDigest(ORG_A, other, two))
        .isEqualTo(new DiffResult.NotFound(DiffResult.Side.OLD));
    assertThat(store.diffByDigest(ORG_A, one, other))
        .isEqualTo(new DiffResult.NotFound(DiffResult.Side.NEW));

    DiffResult candidate = store.diffByDigest(ORG_A, one, policy(X + "p", "1"));
    assertThat(((DiffResult.Compared) candidate).diff().noChangeInContent()).isTrue();
    assertThat(store.diffByDigest(ORG_A, other, policy(X + "p", "1")))
        .isEqualTo(new DiffResult.NotFound(DiffResult.Side.OLD));
    DiffResult invalid = store.diffByDigest(ORG_A, one, utf8("{\n  \"a\": x}"));
    assertThat(invalid)
        .isEqualTo(
            new DiffResult.InvalidPolicy(
                DiffResult.Side.NEW,
                List.of(
                    new PolicyViolation(
                        "/a", "JSON_SYNTAX", new PolicyViolation.Position(9, 2, 8)))));
  }

  @Test
  void anUnreachableDatabaseIsStoreUnavailable() throws IOException {
    PGSimpleDataSource unreachable = new PGSimpleDataSource();
    try (ServerSocket socket = new ServerSocket(0)) {
      unreachable.setURL("jdbc:postgresql://127.0.0.1:" + socket.getLocalPort() + "/ova");
    }
    PolicyStore down =
        new PolicyStore(
            unreachable,
            new PolicyStoreIntegrationTest.MutableClock(Instant.EPOCH),
            UUID::randomUUID);
    String digest = sha256("x");
    List<Runnable> calls =
        List.of(
            () -> down.versionByDigest(ORG_A, digest),
            () -> down.readByDigest(ORG_A, digest),
            () -> down.policies(ORG_A, null, 10),
            () -> down.policies(ORG_A, "a", 10),
            () -> down.versions(ORG_A, X + "p", "1", 5L, 10),
            () -> down.retireByDigest(ORG_A, digest, ALICE),
            () -> down.diffByDigest(ORG_A, digest, digest),
            () -> down.diffByDigest(ORG_A, digest, new byte[0]));
    for (Runnable call : calls) {
      assertThatThrownBy(call::run).isInstanceOf(StoreUnavailableException.class);
    }
  }
}
