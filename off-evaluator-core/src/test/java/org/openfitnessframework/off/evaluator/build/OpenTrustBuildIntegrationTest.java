package org.openfitnessframework.off.evaluator.build;

import static org.assertj.core.api.Assertions.assertThat;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.EvaluationRequest;
import org.openfitnessframework.off.core.model.Evaluator;
import org.openfitnessframework.off.core.model.FitnessDecision;
import org.openfitnessframework.off.core.model.TrustPolicy;
import org.openfitnessframework.off.evaluator.definition.DefinitionFolder;
import org.openfitnessframework.off.evaluator.definition.SupportedSet;
import org.openfitnessframework.off.evaluator.evaluate.Appendix;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationInput;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationRecord;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationResult;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationService;
import org.openfitnessframework.off.evaluator.evaluate.StorePolicyAuthority;
import org.openfitnessframework.off.evaluator.fetch.Allowance;
import org.openfitnessframework.off.evaluator.fetch.FetchLocation;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;
import org.openfitnessframework.off.evaluator.fetch.HostResolver;
import org.openfitnessframework.off.evaluator.observe.CoreMetrics;
import org.openfitnessframework.off.evaluator.policy.DraftStubs;
import org.openfitnessframework.off.evaluator.policy.OpenTrust;
import org.openfitnessframework.off.evaluator.policy.PolicyKind;
import org.openfitnessframework.off.evaluator.policy.PolicyStore;
import org.openfitnessframework.off.evaluator.policy.PolicyVersion;
import org.openfitnessframework.off.evaluator.policy.StoreUnavailableException;
import org.openfitnessframework.off.evaluator.policy.TestStore;
import org.openfitnessframework.off.evaluator.resolve.Resolver;
import org.openfitnessframework.off.evaluator.resolve.ResolverSettings;
import org.openfitnessframework.off.evaluator.resolve.StoreTrustPolicies;

/**
 * PROJ-12, AC-25: open-trust builds against an in-process stub OFC, issuer JWKS served over TLS by
 * a stub whose CA, certificate and keys are made at test time, and the policy store on embedded
 * PostgreSQL: stored, reused, retired, no issuer, concurrent builds, the statement, the record and
 * the re-run of the returned request.
 */
class OpenTrustBuildIntegrationTest {

  private static final String ASSET = RequestBuilderTest.ASSET;
  private static final String HOST = "issuer.test";
  private static final String VALID_FROM = "2026-11-02T10:00:00Z";
  private static final HostResolver LOOPBACK = host -> List.of(InetAddress.getLoopbackAddress());

  @TempDir static Path folder;

  private static EmbeddedPostgres postgres;
  private static DraftStubs.TlsStub issuers;
  private static FetchRules rules;
  private static Appendix appendix;
  private static SupportedSet definitions;

  private StubOfc ofc;
  private DataSource database;
  private PolicyStore store;
  private EvaluationService service;
  private RequestBuilder builder;
  private final List<String> events = new ArrayList<>();

  @BeforeAll
  static void startAll() throws Exception {
    postgres = EmbeddedPostgres.start();
    Path tls = Files.createDirectories(folder.resolve("tls"));
    issuers = DraftStubs.TlsStub.start(tls, HOST);
    rules = FetchRules.of(List.of("ofc.test", HOST), FetchRules.readCertificates(issuers.caFile));
    appendix = new Appendix();
    Path defs = Files.createDirectories(folder.resolve("definitions"));
    Files.write(defs.resolve("completeness.json"), appendix.completeness);
    Files.write(defs.resolve("conformity.json"), appendix.conformity);
    definitions = DefinitionFolder.read(defs);
  }

  @AfterAll
  static void stopAll() throws Exception {
    issuers.close();
    postgres.close();
  }

  @BeforeEach
  void start() throws Exception {
    ofc = new StubOfc();
    ofc.put(appendix.profile);
    issuers.answers.clear();
    issuers.requests.clear();
    database = TestStore.freshDatabase(postgres);
    Clock clock = Clock.fixed(RequestBuilderTest.NOW, ZoneOffset.UTC);
    store = new PolicyStore(database, clock, UUID::randomUUID);
    ResolverSettings settings =
        new ResolverSettings(
            FetchLocation.base(ofc.base(), rules),
            List.of(),
            List.of(),
            Duration.ofSeconds(10),
            ResolverSettings.DEFAULT_PARALLELISM,
            Duration.ofMinutes(2),
            ResolverSettings.DEFAULT_CACHE_BYTES);
    Resolver resolver =
        new Resolver(settings, rules, LOOPBACK, new StoreTrustPolicies(store), clock);
    service =
        new EvaluationService(
            resolver,
            new StorePolicyAuthority(store),
            definitions,
            new Evaluator("https://ova.test/ova", "1.0.0"),
            clock,
            UUID::randomUUID);
    CoreMetrics metrics =
        new CoreMetrics() {
          @Override
          public void openTrust(String policy, int trusted, int leftOut) {
            events.add(policy + " " + trusted + " " + leftOut);
          }
        };
    builder =
        new RequestBuilder(
            service,
            resolver,
            BuildPolicies.store(store),
            new OfcDiscovery(
                FetchLocation.base(ofc.base(), rules),
                rules,
                LOOPBACK,
                Duration.ofSeconds(10),
                clock,
                CoreMetrics.NONE),
            clock,
            new OpenTrust(rules, LOOPBACK),
            OpenTrustPolicies.store(store),
            metrics);
  }

  @AfterEach
  void stop() {
    ofc.close();
  }

  // --- helpers ---------------------------------------------------------------------------------

  private static String issuer(String path) {
    return "https://" + HOST + ":" + issuers.port() + path;
  }

  private static Appendix.IssuerKey key(String name) {
    return Appendix.IssuerKey.of("https://" + HOST + "/keys#" + name);
  }

  /** Serves one key at the issuer and lists one report it signed. */
  private String issued(String path, String report, Appendix.IssuerKey key) {
    issuers.json(path, DraftStubs.jwks(key.jwk()));
    return listed(path, report, key);
  }

  private String listed(String path, String report, Appendix.IssuerKey key) {
    byte[] jws = appendix.report("https://validator.example/reports/" + report, issuer(path), key);
    return ofc.listReport(jws, VALID_FROM, issuer(path), true);
  }

  private static BuildBody openBody() {
    String json = RequestBuilderTest.body(pinnedProfile(), ",\"trust\":\"open\"");
    BuildBodyReader.Read read =
        BuildBodyReader.read(
            json.getBytes(StandardCharsets.UTF_8),
            true,
            Clock.fixed(RequestBuilderTest.NOW, ZoneOffset.UTC),
            UUID::randomUUID);
    assertThat(read).isInstanceOf(BuildBodyReader.Read.Valid.class);
    BuildBody body = ((BuildBodyReader.Read.Valid) read).body();
    assertThat(body.openTrust()).isTrue();
    assertThat(body.trustPolicy()).isNull();
    return body;
  }

  private BuildOutcome build(String org) throws InterruptedException {
    return builder.build(openBody(), org, "erin", null, Allowance.NONE, "req-1");
  }

  private static BuildOutcome.Decided decided(BuildOutcome outcome) {
    assertThat(outcome).isInstanceOf(BuildOutcome.Decided.class);
    return (BuildOutcome.Decided) outcome;
  }

  private long count(String sql) {
    return TestStore.count(database, sql);
  }

  /** The decision as JSON without {@code id}, {@code decidedAt} and the first limitation. */
  private static JsonObject comparable(FitnessDecision decision) {
    JsonObject json = (JsonObject) OffJson.parse(Jcs.write(decision).value()).value();
    Map<String, JsonValue> members = new LinkedHashMap<>(json.members());
    members.remove("id");
    members.remove("decidedAt");
    List<JsonValue> limitations =
        new ArrayList<>(
            ((JsonArray) Objects.requireNonNull(members.get("limitations"))).elements());
    limitations.removeFirst();
    members.put("limitations", new JsonArray(limitations));
    return new JsonObject(members);
  }

  // --- tests -----------------------------------------------------------------------------------

  @Test
  void anOpenTrustBuildIsStoredPinnedStatedAndRecorded() throws Exception {
    Appendix.IssuerKey good = key("good-1");
    issued("/good", "good-1", good);
    // EC-1: an issuer with RSA keys only; its report is excluded as UNTRUSTED_ISSUER
    issuers.json("/rsa", DraftStubs.jwks(DraftStubs.rsa("https://" + HOST + "/keys#rsa")));
    String rsaReport = listed("/rsa", "rsa-1", key("rsa-signer"));

    BuildOutcome.Decided decided = decided(build("org-open"));

    FitnessDecision decision = decided.decided().decision();
    assertThat(decision.result()).hasToString("FIT");
    // AC-14: the discovery line followed by the open-trust sentence, one line
    String statement = decision.limitations().getFirst();
    assertThat(statement)
        .isEqualTo(
            RequestBuilder.discoveryLine(ASSET, Instant.parse("2026-11-28T12:00:03Z"), false)
                + " Open trust: no curated trust policy was applied; every issuer of these"
                + " reports with a usable EC P-256 key was trusted for the profile's"
                + " definitions.")
        .doesNotContain("\n");
    // AC-11: stored as generated with a change record of the caller's sub
    List<PolicyVersion> versions = store.list("org-open").getFirst().versions();
    assertThat(versions).hasSize(1);
    PolicyVersion version = versions.getFirst();
    assertThat(version.policyId()).isEqualTo(OpenTrust.POLICY_ID);
    assertThat(version.kind()).isEqualTo(PolicyKind.GENERATED);
    assertThat(
            count("SELECT count(*) FROM policy_change WHERE action = 'generated' AND sub = 'erin'"))
        .isEqualTo(1);
    // AC-13: the request pins it
    EvaluationRequest request =
        EvaluationRequest.read(Objects.requireNonNull(decided.decided().requestJson())).value();
    ArtifactRef pinned = new ArtifactRef(OpenTrust.POLICY_ID, Digests.sha256(storedBytes(version)));
    assertThat(request.trustPolicy()).isEqualTo(pinned);
    assertThat(request.requiredExtensions()).isNull();
    TrustPolicy policy = TrustPolicy.read(storedBytes(version)).value();
    assertThat(policy.trustedIssuers()).hasSize(1);
    assertThat(policy.trustedIssuers().getFirst().issuer()).isEqualTo(issuer("/good"));
    // AC-15, AC-16
    EvaluationRecord.PolicyEntry entry =
        Objects.requireNonNull(decided.decided().record().trustPolicy());
    assertThat(entry.kind()).isEqualTo(PolicyKind.GENERATED);
    assertThat(entry.state()).isEqualTo(EvaluationRecord.PolicyState.AUTHORIZED);
    OpenTrustRecord record = Objects.requireNonNull(decided.openTrust());
    assertThat(record.policy()).isEqualTo(OpenTrustPolicies.Use.STORED);
    assertThat(record.issuers())
        .containsExactly(
            new OpenTrust.IssuerOutcome(issuer("/good"), 1, null, null),
            new OpenTrust.IssuerOutcome(issuer("/rsa"), null, OpenTrust.Code.NO_USABLE_KEY, null));
    assertThat(record.notes())
        .containsExactly(
            new OpenTrust.Note(
                issuer("/rsa"),
                OpenTrust.NoteCode.KEY_NOT_P256,
                "https://" + HOST + "/keys#rsa",
                null));
    EvaluationRecord.ReportEntry excluded =
        decided.decided().record().reports().stream()
            .filter(r -> r.ref().digest().value().equals(rsaReport))
            .findFirst()
            .orElseThrow();
    assertThat(excluded.reasons()).contains("UNTRUSTED_ISSUER");
    assertThat(events).containsExactly("stored 1 1");
  }

  @Test
  void theSameBuildReusesTheVersionAndGivesTheSameBytes() throws Exception {
    issued("/r", "r-1", key("r-1"));

    BuildOutcome.Decided first = decided(build("org-reuse"));
    BuildOutcome.Decided second = decided(build("org-reuse"));

    // AC-11, AC-18
    assertThat(Objects.requireNonNull(second.openTrust()).policy())
        .isEqualTo(OpenTrustPolicies.Use.REUSED);
    assertThat(count("SELECT count(*) FROM policy_version WHERE organisation = 'org-reuse'"))
        .isEqualTo(1);
    assertThat(count("SELECT count(*) FROM policy_change")).isEqualTo(1);
    assertThat(second.decided().requestJson()).isEqualTo(first.decided().requestJson());
    assertThat(comparable(second.decided().decision()))
        .isEqualTo(comparable(first.decided().decision()));
    assertThat(second.decided().decision().limitations().getFirst())
        .isEqualTo(first.decided().decision().limitations().getFirst());
    assertThat(events).containsExactly("stored 1 0", "reused 1 0");
    // EC-9: one fetch per build
    assertThat(issuers.count("/r")).isEqualTo(2);
  }

  @Test
  void theReturnedRequestGivesTheSameDecisionWhenPostedAgain() throws Exception {
    issued("/rerun", "rerun-1", key("rerun-1"));
    issuers.json("/rerun-down", "{\"keys\":[]}");
    listed("/rerun-down", "rerun-2", key("rerun-2"));
    BuildOutcome.Decided built = decided(build("org-rerun"));

    EvaluationResult again =
        service.evaluate(
            new EvaluationInput(
                Objects.requireNonNull(built.decided().requestJson()),
                List.of(),
                "org-rerun",
                null));

    // AC-17
    assertThat(again).isInstanceOf(EvaluationResult.Decided.class);
    EvaluationResult.Decided rerun = (EvaluationResult.Decided) again;
    assertThat(comparable(rerun.decision())).isEqualTo(comparable(built.decided().decision()));
    assertThat(rerun.decision().id()).isNotEqualTo(built.decided().decision().id());
    assertThat(Objects.requireNonNull(rerun.record().trustPolicy()).kind())
        .isEqualTo(PolicyKind.GENERATED);
  }

  @Test
  void identicalBytesThatAreRetiredRefuseTheBuildAndNewKeysGoOn() throws Exception {
    Appendix.IssuerKey first = key("ret-1");
    issued("/ret", "ret-1", first);
    BuildOutcome.Decided stored = decided(build("org-retired"));
    String digest =
        Objects.requireNonNull(stored.decided().record().trustPolicy()).ref().digest().value();
    store.retireByDigest("org-retired", digest, "alice");

    BuildOutcome refused = build("org-retired");

    // AC-12
    assertThat(refused).isEqualTo(new BuildOutcome.OpenTrustRetired(digest));
    assertThat(count("SELECT count(*) FROM policy_version")).isEqualTo(1);
    // EC-4: a new key makes other content, which is stored, and the build goes on
    Appendix.IssuerKey second = key("ret-2");
    issuers.json("/ret", DraftStubs.jwks(first.jwk(), second.jwk()));
    BuildOutcome.Decided renewed = decided(build("org-retired"));
    assertThat(Objects.requireNonNull(renewed.openTrust()).policy())
        .isEqualTo(OpenTrustPolicies.Use.STORED);
    assertThat(count("SELECT count(*) FROM policy_version")).isEqualTo(2);
    assertThat(events).containsExactly("stored 1 0", "refused 1 0", "stored 1 0");
  }

  @Test
  void aListedIssuerThatDiffersFromTheReportsIssuerIsTrustedButTheReportExcluded()
      throws Exception {
    // EC-5: the OFC lists /listed; the credential inside names /inside
    Appendix.IssuerKey signer = key("inside-1");
    issuers.json("/listed", DraftStubs.jwks(signer.jwk()));
    byte[] jws =
        appendix.report("https://validator.example/reports/odd", issuer("/inside"), signer);
    String hex = ofc.listReport(jws, VALID_FROM, issuer("/listed"), true);

    BuildOutcome.Decided decided = decided(build("org-odd"));

    TrustPolicy policy =
        TrustPolicy.read(storedBytes(store.list("org-odd").getFirst().versions().getFirst()))
            .value();
    assertThat(policy.trustedIssuers()).hasSize(1);
    assertThat(policy.trustedIssuers().getFirst().issuer()).isEqualTo(issuer("/listed"));
    EvaluationRecord.ReportEntry report =
        decided.decided().record().reports().stream()
            .filter(r -> r.ref().digest().value().equals(hex))
            .findFirst()
            .orElseThrow();
    assertThat(report.reasons()).contains("UNTRUSTED_ISSUER");
    assertThat(issuers.count("/inside")).isZero();
  }

  @Test
  void moreThanTenThousandReportsStopTheSearchAndTheirIssuerIsFetchedOnce() throws Exception {
    // EC-6, EC-9: one issuer in every listing, more than 10,000 listings
    issuers.json("/many", DraftStubs.jwks(key("many-1").jwk()));
    for (int i = 0; i < 10_500; i++) {
      String hex = String.format("%064x", i + 1);
      ofc.reports.add(
          new StubOfc.Item(hex, "/artifacts/sha256/" + hex, VALID_FROM, null, issuer("/many")));
    }

    BuildOutcome.Decided decided = decided(build("org-many"));

    assertThat(decided.discovery().stopped()).isTrue();
    assertThat(issuers.count("/many")).isEqualTo(1);
    FitnessDecision decision = decided.decided().decision();
    assertThat(decision.errors()).extracting(e -> e.code()).contains("RESOURCE_LIMIT");
    assertThat(decision.limitations().getFirst())
        .contains("the search stopped after more than 10,000 reports.")
        .endsWith(RequestBuilder.OPEN_TRUST_SENTENCE)
        .doesNotContain("\n");
    assertThat(Objects.requireNonNull(decided.openTrust()).issuers())
        .containsExactly(new OpenTrust.IssuerOutcome(issuer("/many"), 1, null, null));
  }

  @Test
  void noIssuerLeftIsARefusalAndNothingIsStored() throws Exception {
    // EC-2: no report at all
    BuildOutcome none = build("org-none");
    assertThat(none).isEqualTo(new BuildOutcome.OpenTrustNoIssuer(List.of()));

    // AC-8: every issuer left out
    issuers.answer("/gone", DraftStubs.Reply.status(503));
    listed("/gone", "gone-1", key("gone-1"));
    BuildOutcome gone = build("org-none");
    assertThat(gone)
        .isEqualTo(
            new BuildOutcome.OpenTrustNoIssuer(
                List.of(
                    new OpenTrust.IssuerOutcome(
                        issuer("/gone"), null, OpenTrust.Code.JWKS_UNAVAILABLE, "status"))));
    assertThat(count("SELECT count(*) FROM policy_version")).isZero();
    assertThat(count("SELECT count(*) FROM policy_change")).isZero();
    assertThat(events).containsExactly("refused 0 0", "refused 0 1");
  }

  @Test
  void concurrentBuildsWithTheSameBytesLeaveOneVersion() throws Exception {
    issued("/c", "c-1", key("c-1"));
    ExecutorService executor = Executors.newFixedThreadPool(6);
    try {
      List<Callable<BuildOutcome>> calls = new ArrayList<>();
      for (int n = 0; n < 6; n++) {
        calls.add(() -> build("org-concurrent"));
      }
      List<OpenTrustPolicies.Use> uses = new ArrayList<>();
      for (Future<BuildOutcome> future : executor.invokeAll(calls)) {
        uses.add(Objects.requireNonNull(decided(future.get()).openTrust()).policy());
      }
      // AC-11 (PROJ-4 AC-9)
      assertThat(uses).containsOnlyOnce(OpenTrustPolicies.Use.STORED);
      assertThat(uses).filteredOn(u -> u == OpenTrustPolicies.Use.REUSED).hasSize(5);
    } finally {
      executor.shutdownNow();
    }
    assertThat(count("SELECT count(*) FROM policy_version")).isEqualTo(1);
    assertThat(count("SELECT count(*) FROM policy_change")).isEqualTo(1);
  }

  @Test
  void aCuratedBuildNamingTheOpenTrustIdPinsTheNewestGeneratedVersion() throws Exception {
    issued("/ec7", "ec7-1", key("ec7-1"));
    BuildOutcome.Decided generated = decided(build("org-ec7"));
    ArtifactRef ref = Objects.requireNonNull(generated.decided().record().trustPolicy()).ref();
    String json =
        RequestBuilderTest.body(
            pinnedProfile(), ",\"trustPolicy\":{\"id\":\"urn:ova:open-trust\"}");
    BuildBodyReader.Read read =
        BuildBodyReader.read(
            json.getBytes(StandardCharsets.UTF_8),
            true,
            Clock.fixed(RequestBuilderTest.NOW, ZoneOffset.UTC),
            UUID::randomUUID);
    BuildBody body = ((BuildBodyReader.Read.Valid) read).body();

    BuildOutcome.Decided curated =
        decided(builder.build(body, "org-ec7", "erin", null, Allowance.NONE, null));

    // EC-7: nothing is generated
    assertThat(curated.openTrust()).isNull();
    assertThat(Objects.requireNonNull(curated.decided().record().trustPolicy()).ref())
        .isEqualTo(ref);
    assertThat(curated.decided().decision().limitations().getFirst()).doesNotContain("Open trust");
    assertThat(issuers.count("/ec7")).isEqualTo(1);
    assertThat(count("SELECT count(*) FROM policy_version")).isEqualTo(1);
  }

  @Test
  void aListingWithoutIssuerMakesTheSearchFail() throws Exception {
    byte[] jws =
        appendix.report("https://validator.example/reports/no-issuer", issuer("/x"), key("x-1"));
    ofc.listReport(jws, VALID_FROM, null, false);

    // AC-2: the issuer the OFC lists is needed
    assertThat(build("org-listing")).isEqualTo(new BuildOutcome.OfcUnavailable("invalid-page"));
  }

  @Test
  void aStoreThatCannotBeReachedIsPassedOn() throws Exception {
    issued("/down", "down-1", key("down-1"));
    RequestBuilder down =
        new RequestBuilder(
            service,
            new Resolver(
                new ResolverSettings(
                    FetchLocation.base(ofc.base(), rules),
                    List.of(),
                    List.of(),
                    Duration.ofSeconds(10),
                    ResolverSettings.DEFAULT_PARALLELISM,
                    Duration.ofMinutes(2),
                    ResolverSettings.DEFAULT_CACHE_BYTES),
                rules,
                LOOPBACK,
                null,
                Clock.fixed(RequestBuilderTest.NOW, ZoneOffset.UTC)),
            BuildPolicies.store(store),
            new OfcDiscovery(
                FetchLocation.base(ofc.base(), rules),
                rules,
                LOOPBACK,
                Duration.ofSeconds(10),
                Clock.fixed(RequestBuilderTest.NOW, ZoneOffset.UTC),
                CoreMetrics.NONE),
            Clock.fixed(RequestBuilderTest.NOW, ZoneOffset.UTC),
            new OpenTrust(rules, LOOPBACK),
            (organisation, sub, policy) -> {
              throw new StoreUnavailableException(new java.sql.SQLException("down", "08006"));
            },
            CoreMetrics.NONE);

    // AC-12: the API answers 503 STORE_UNAVAILABLE for this exception
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> down.build(openBody(), "org-down", "erin", null, Allowance.NONE, null))
        .isInstanceOf(StoreUnavailableException.class);
  }

  private byte[] storedBytes(PolicyVersion version) {
    return store.readByDigest(version.organisation(), version.digest()).orElseThrow().bytes();
  }

  private static String pinnedProfile() {
    ArtifactRef ref = appendix.profileRef();
    return "\"profile\":{\"id\":\""
        + ref.id()
        + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
        + ref.digest().value()
        + "\"}}";
  }
}
