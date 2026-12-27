package org.openfitnessframework.off.evaluator.server.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.openfitnessframework.off.evaluator.server.TestGateway.claims;

import ch.qos.logback.classic.spi.ILoggingEvent;
import io.javalin.Javalin;
import io.prometheus.metrics.expositionformats.PrometheusTextFormatWriter;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.Evaluator;
import org.openfitnessframework.off.evaluator.build.BuildPolicies;
import org.openfitnessframework.off.evaluator.build.OfcDiscovery;
import org.openfitnessframework.off.evaluator.build.RequestBuilder;
import org.openfitnessframework.off.evaluator.db.DatabaseMigrator;
import org.openfitnessframework.off.evaluator.definition.DefinitionFolder;
import org.openfitnessframework.off.evaluator.definition.SupportedSet;
import org.openfitnessframework.off.evaluator.evaluate.ByteBudget;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationService;
import org.openfitnessframework.off.evaluator.evaluate.StorePolicyAuthority;
import org.openfitnessframework.off.evaluator.fetch.FetchLocation;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;
import org.openfitnessframework.off.evaluator.fetch.Fetcher;
import org.openfitnessframework.off.evaluator.fetch.HostResolver;
import org.openfitnessframework.off.evaluator.policy.PolicyStore;
import org.openfitnessframework.off.evaluator.resolve.Resolver;
import org.openfitnessframework.off.evaluator.resolve.ResolverSettings;
import org.openfitnessframework.off.evaluator.resolve.StoreTrustPolicies;
import org.openfitnessframework.off.evaluator.server.Appendix;
import org.openfitnessframework.off.evaluator.server.LogCapture;
import org.openfitnessframework.off.evaluator.server.MutableClock;
import org.openfitnessframework.off.evaluator.server.StubOfc;
import org.openfitnessframework.off.evaluator.server.TestDatabase;
import org.openfitnessframework.off.evaluator.server.TestGateway;
import org.openfitnessframework.off.evaluator.server.gateway.GatewayKeys;
import org.openfitnessframework.off.evaluator.server.gateway.GatewaySettings;
import org.openfitnessframework.off.evaluator.server.gateway.TokenVerifier;
import org.openfitnessframework.off.evaluator.server.metrics.OvaMetrics;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** PROJ-11 over HTTP against an in-process stub OFC, every answer validated against the API. */
class BuildApiTest {

  private static final Instant NOW = Instant.parse("2026-11-28T12:00:05Z");
  private static final String BUILD = "/v1/evaluations:build";
  private static final String EVALUATIONS = "/v1/evaluations";
  private static final String POLICIES = "/v1/policies";
  private static final String RETIRE = "/v1/policies/sha256/{hex}/retire";
  private static final String PURPOSE = "https://purposes.example.org/3d-city-model";
  private static final String VALID_FROM = "2026-11-02T10:00:00Z";
  private static final FetchRules RULES = FetchRules.of(List.of("ofc.test"), List.of());
  private static final HostResolver LOOPBACK = host -> List.of(InetAddress.getLoopbackAddress());

  @TempDir static Path folder;

  private static EmbeddedPostgres postgres;
  private static TestGateway gateway;
  private static StubOfc ofc;
  private static Javalin app;
  private static Javalin withoutOfc;
  private static ApiHarness api;
  private static ApiHarness apiWithoutOfc;
  private static Appendix appendix;
  private static ByteBudget budget;
  private static OvaMetrics metrics;

  @BeforeAll
  static void start() throws Exception {
    postgres = EmbeddedPostgres.start();
    new DatabaseMigrator().migrate(TestDatabase.settings(postgres));
    gateway = new TestGateway();
    ofc = new StubOfc();
    appendix = new Appendix();
    Files.write(folder.resolve("completeness.json"), appendix.completeness);
    Files.write(folder.resolve("conformity.json"), appendix.conformity);
    SupportedSet definitions = DefinitionFolder.read(folder);
    MutableClock clock = new MutableClock(NOW);
    PolicyStore store = new PolicyStore(postgres.getPostgresDatabase(), clock, UUID::randomUUID);
    FetchLocation base = FetchLocation.base(ofc.base(), RULES);
    ResolverSettings settings =
        new ResolverSettings(
            base,
            List.of(),
            List.of(),
            Duration.ofSeconds(10),
            ResolverSettings.DEFAULT_PARALLELISM,
            Duration.ofMinutes(2),
            ResolverSettings.DEFAULT_CACHE_BYTES);
    Resolver resolver =
        new Resolver(settings, RULES, LOOPBACK, new StoreTrustPolicies(store), clock);
    EvaluationService service =
        new EvaluationService(
            resolver,
            new StorePolicyAuthority(store),
            definitions,
            new Evaluator("https://ova.test/ova", "9.9.9"),
            Clock.fixed(NOW, ZoneOffset.UTC),
            UUID::randomUUID);
    budget = new ByteBudget(4_000_000, Duration.ofMillis(300));
    metrics = new OvaMetrics("9.9.9", "abc");
    OfcDiscovery discovery =
        new OfcDiscovery(base, RULES, LOOPBACK, Duration.ofSeconds(10), clock, metrics);
    BuildApi builds =
        new BuildApi(
            new RequestBuilder(service, resolver, BuildPolicies.store(store), discovery, clock),
            budget,
            clock,
            UUID::randomUUID,
            metrics);
    BuildApi noOfc =
        new BuildApi(
            new RequestBuilder(service, resolver, BuildPolicies.store(store), null, clock),
            budget,
            clock,
            UUID::randomUUID,
            null);
    app = server(store, clock, service, builds).start();
    withoutOfc = server(store, clock, service, noOfc).start();
    api = new ApiHarness(app);
    apiWithoutOfc = new ApiHarness(withoutOfc);
  }

  private static Javalin server(
      PolicyStore store, MutableClock clock, EvaluationService service, BuildApi builds) {
    GatewaySettings settings = SignedInApiTest.settings(gateway);
    GatewayKeys keys =
        new GatewayKeys(
            settings.jwksUrl(),
            settings.jwksMaxAge(),
            new Fetcher(FetchRules.of(List.of("127.0.0.1"), List.of())),
            clock);
    return OvaServer.create(
        0,
        () -> true,
        OpenApiDocument.loadAsJson(),
        new SignedInApi(
            new TokenVerifier(settings, keys, clock),
            store,
            ProblemCatalogue.load(),
            new EvaluationApi(service, budget, 200_000),
            null,
            builds));
  }

  @AfterAll
  static void stop() throws IOException {
    app.stop();
    withoutOfc.stop();
    ofc.close();
    gateway.close();
    postgres.close();
  }

  @BeforeEach
  void freshOfc() {
    ofc.reset();
    ofc.put(appendix.profile);
  }

  // --- helpers ---------------------------------------------------------------------------------

  private static String org() {
    return "org-" + UUID.randomUUID();
  }

  private static String token(String org, @Nullable Object roles) {
    return gateway.es256(claims(NOW, "alice", org, roles));
  }

  private static String evaluator(String org) {
    return token(org, List.of("ova:evaluate"));
  }

  private static void publish(String org, byte[] policy) {
    ApiHarness.Answer answer =
        api.post(
            POLICIES,
            POLICIES,
            token(org, List.of("ova:policy-admin")),
            "application/json",
            policy);
    assertThat(answer.status()).isEqualTo(201);
  }

  private static String subject(String assetId) {
    return "{\"assetId\":\""
        + assetId
        + "\",\"representationId\":\"https://data.city.example/buildings/geopackage\","
        + "\"snapshotId\":\"https://data.city.example/buildings/snapshots/2026-11-01\","
        + "\"digestKind\":\"content\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":"
        + "\"94cb6a728b545adccb461ebb4f34088002a6dd57160f4e8203c07e1f11ad0df6\"}}";
  }

  private static String pinnedProfile() {
    ArtifactRef ref = appendix.profileRef();
    return "\"profile\":{\"id\":\""
        + ref.id()
        + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
        + ref.digest().value()
        + "\"}}";
  }

  private static String policyById() {
    return "\"trustPolicy\":{\"id\":\"" + Appendix.POLICY_ID + "\"}";
  }

  private static String policyByDigest(byte[] policy) {
    return "\"trustPolicy\":{\"id\":\""
        + Appendix.POLICY_ID
        + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
        + Appendix.sha(policy).value()
        + "\"}}";
  }

  private static byte[] body(String... members) {
    return ("{\"subject\":"
            + subject("https://data.city.example/buildings")
            + ","
            + String.join(",", members)
            + ",\"evaluatedAt\":\"2026-11-28T12:00:00Z\""
            + ",\"id\":\"https://city.example/evaluations/built-1\"}")
        .getBytes(StandardCharsets.UTF_8);
  }

  private static ApiHarness.Answer build(@Nullable String token, byte[] body) {
    return api.post(BUILD, BUILD, token, "application/json", body);
  }

  private static String text(ApiHarness.Answer answer) {
    return new String(answer.bytes(), StandardCharsets.UTF_8);
  }

  private static String scrape() throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    PrometheusTextFormatWriter.create().write(out, metrics.registry().scrape());
    return out.toString(StandardCharsets.UTF_8);
  }

  // --- AC-1, AC-2: sign-in and body ------------------------------------------------------------

  @Test
  void ac1SignInAndTheEvaluateRoleBeforeTheBodyIsRead() {
    String org = org();
    try (LogCapture logs = new LogCapture()) {
      assertThat(build(null, body(pinnedProfile(), policyById())).code())
          .isEqualTo("AUTHENTICATION_FAILED");
      assertThat(build(token(org, List.of("ova:policy-admin")), body("x")).code())
          .isEqualTo("ROLE_MISSING");
      // refusals log their problem code (AC-33)
      assertThat(logs.events("build.refused").toString()).doesNotContain("data.city.example");
      assertThat(logs.events("build.refused")).hasSize(2);
    }
    assertThat(ofc.targets).isEmpty();
  }

  @Test
  void ac2MediaTypeSizeAndJsonObject() {
    String token = evaluator(org());
    ApiHarness.Answer xml = api.post(BUILD, BUILD, token, "application/xml", body("x"));
    assertThat(xml.status()).isEqualTo(415);
    assertThat(xml.code()).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
    ApiHarness.Answer large =
        api.post(
            BUILD,
            BUILD,
            token,
            "application/json; charset=utf-8",
            new byte[(int) BuildApi.MAX_BODY_BYTES + 1]);
    assertThat(large.status()).isEqualTo(413);
    assertThat(large.code()).isEqualTo("REQUEST_TOO_LARGE");
    assertThat(build(token, "[1]".getBytes(StandardCharsets.UTF_8)).code())
        .isEqualTo("INVALID_BODY");
    assertThat(build(token, "{".getBytes(StandardCharsets.UTF_8)).code()).isEqualTo("INVALID_BODY");
    assertThat(ofc.targets).isEmpty();
    assertThat(budget.used()).isZero();
  }

  @Test
  void ac3InvalidMembersAreBuildInvalidWithViolations() {
    String token = evaluator(org());
    try (LogCapture logs = new LogCapture()) {
      ApiHarness.Answer answer =
          build(token, body(pinnedProfile(), "\"purpose\":\"" + PURPOSE + "\"", "\"x\":1"));

      assertThat(answer.status()).isEqualTo(422);
      assertThat(answer.code()).isEqualTo("BUILD_INVALID");
      assertThat(answer.json().path("violations").toString())
          .contains("CONFLICTING_MEMBER", "/x", "UNKNOWN_MEMBER", "/trustPolicy");
      assertThat(logs.single("build.refused").getKeyValuePairs().toString())
          .contains("BUILD_INVALID");
    }
    assertThat(ofc.targets).isEmpty();
  }

  @Test
  void ec3AnAssetIdLongerThan2048CharactersIsRefusedWithoutAskingTheOfc() {
    String token = evaluator(org());
    String asset = "https://data.city.example/" + "a".repeat(2048);
    byte[] body =
        ("{\"subject\":" + subject(asset) + "," + pinnedProfile() + "," + policyById() + "}")
            .getBytes(StandardCharsets.UTF_8);

    ApiHarness.Answer answer = build(token, body);

    assertThat(answer.code()).isEqualTo("BUILD_INVALID");
    assertThat(answer.json().path("violations").toString()).contains("/subject/assetId");
    assertThat(ofc.targets).isEmpty();
  }

  // --- AC-5, AC-6 ------------------------------------------------------------------------------

  @Test
  void ac5DecidedAtIsCheckedBeforeTheOfcIsAsked() {
    String org = org();
    publish(org, appendix.policy);
    String token = evaluator(org);
    byte[] body = body(pinnedProfile(), policyById());

    assertThat(api.post(BUILD, BUILD + "?decidedAt=yesterday", token, "application/json", body))
        .extracting(ApiHarness.Answer::code)
        .isEqualTo("INVALID_DECIDED_AT");
    assertThat(
            api.post(
                    BUILD,
                    BUILD + "?decidedAt=2026-11-27T00:00:00Z",
                    token,
                    "application/json",
                    body)
                .code())
        .isEqualTo("DECIDED_AT_BEFORE_EVALUATED_AT");
    byte[] future =
        ("{\"subject\":"
                + subject("https://data.city.example/buildings")
                + ","
                + pinnedProfile()
                + ","
                + policyById()
                + ",\"evaluatedAt\":\"2027-01-01T00:00:00Z\"}")
            .getBytes(StandardCharsets.UTF_8);
    assertThat(build(token, future).code()).isEqualTo("EVALUATED_AT_IN_FUTURE");
    assertThat(ofc.targets).isEmpty();
  }

  @Test
  void ac6WithoutAnOfcTheAnswerIs503WithoutRetryAfter() {
    String org = org();
    publish(org, appendix.policy);

    ApiHarness.Answer answer =
        apiWithoutOfc.post(
            BUILD, BUILD, evaluator(org), "application/json", body(pinnedProfile(), policyById()));

    assertThat(answer.status()).isEqualTo(503);
    assertThat(answer.code()).isEqualTo("OFC_NOT_CONFIGURED");
    assertThat(answer.header("Retry-After")).isNull();
  }

  // --- AC-7, AC-8: trust policy ----------------------------------------------------------------

  @Test
  void ac7ToAc8PolicyNotFoundAndRetired() {
    String org = org();
    String token = evaluator(org);
    ApiHarness.Answer missing = build(token, body(pinnedProfile(), policyById()));
    assertThat(missing.status()).isEqualTo(422);
    assertThat(missing.code()).isEqualTo("POLICY_NOT_FOUND");
    assertThat(missing.json().path("detail").asString()).contains("no version that is");

    // another organisation's version is not found either
    String other = org();
    publish(other, appendix.policy);
    assertThat(build(token, body(pinnedProfile(), policyByDigest(appendix.policy))).code())
        .isEqualTo("POLICY_NOT_FOUND");

    byte[] old = appendix.policyVersion("1");
    publish(org, old);
    api.post(
        RETIRE,
        "/v1/policies/sha256/" + Appendix.sha(old).value() + "/retire",
        token(org, List.of("ova:policy-admin")),
        null,
        null);
    ApiHarness.Answer retired = build(token, body(pinnedProfile(), policyByDigest(old)));
    assertThat(retired.status()).isEqualTo(422);
    assertThat(retired.code()).isEqualTo("POLICY_RETIRED");
    // by id alone, the only version is retired
    assertThat(build(token, body(pinnedProfile(), policyById())).code())
        .isEqualTo("POLICY_NOT_FOUND");
    assertThat(ofc.targets).isEmpty();
  }

  // --- AC-10, AC-11: profile -------------------------------------------------------------------

  @Test
  void ac11ProfileAmbiguousAndNotFound() {
    String org = org();
    publish(org, appendix.policy);
    String token = evaluator(org);
    String hex = Appendix.sha(appendix.profile).value();

    ApiHarness.Answer none = build(token, body("\"purpose\":\"" + PURPOSE + "\"", policyById()));
    assertThat(none.status()).isEqualTo(422);
    assertThat(none.code()).isEqualTo("PROFILE_NOT_FOUND");

    ofc.profiles.add(new StubOfc.Profile(appendix.profileRef().id(), "1.0.0", hex));
    ofc.profiles.add(new StubOfc.Profile(appendix.profileRef().id(), "1.1.0", "b".repeat(64)));
    ApiHarness.Answer ambiguous =
        build(token, body("\"purpose\":\"" + PURPOSE + "\"", policyById()));
    assertThat(ambiguous.status()).isEqualTo(422);
    assertThat(ambiguous.code()).isEqualTo("PROFILE_AMBIGUOUS");
    assertThat(ambiguous.json().path("versions").toString()).contains("1.0.0", "1.1.0");
  }

  @Test
  void ac10APinnedProfileNoSourceHoldsListsEverySourceAsked() {
    String org = org();
    publish(org, appendix.policy);
    String missing =
        "\"profile\":{\"id\":\"https://profiles.example.org/missing.json\","
            + "\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
            + "0".repeat(64)
            + "\"}}";

    ApiHarness.Answer answer = build(evaluator(org), body(missing, policyById()));

    assertThat(answer.status()).as(text(answer)).isEqualTo(422);
    assertThat(answer.code()).isEqualTo("PROFILE_NOT_FOUND");
    assertThat(answer.json().path("sources").isArray()).isTrue();
    assertThat(answer.json().path("sources")).isNotEmpty();
    assertThat(answer.json().path("detail").asString()).contains("Sources asked");
  }

  // --- AC-18 -----------------------------------------------------------------------------------

  @Test
  void ac18AnOfcThatFailsIs503WithRetryAfter() throws IOException {
    String org = org();
    publish(org, appendix.policy);
    ofc.override("/ofc/v1/reports", StubOfc.Canned.of(500, "{}"));

    try (LogCapture logs = new LogCapture()) {
      ApiHarness.Answer answer = build(evaluator(org), body(pinnedProfile(), policyById()));

      assertThat(answer.status()).isEqualTo(503);
      assertThat(answer.code()).isEqualTo("OFC_UNAVAILABLE");
      assertThat(answer.header("Retry-After")).isEqualTo(BuildApi.RETRY_AFTER_OFC);
      assertThat(logs.single("discovery.failed").getKeyValuePairs().toString())
          .contains("reports")
          .doesNotContain("data.city.example");
      assertThat(logs.names()).doesNotContain("evaluation.decided");
    }
    assertThat(scrape())
        .contains("ova_discovery_searches_total{result=\"unavailable\",target=\"reports\"}");
  }

  // --- AC-21 to AC-25, AC-33, AC-34: the answer ------------------------------------------------

  @Test
  void aBuildByPurposeDecidesFitAndTheRequestReRunsToTheSameDecision() throws IOException {
    String org = org();
    publish(org, appendix.policy);
    String token = evaluator(org);
    String profileHex = Appendix.sha(appendix.profile).value();
    ofc.profiles.add(new StubOfc.Profile(appendix.profileRef().id(), "1.0.0", profileHex));
    byte[] report = appendix.report("https://validator.example/reports/b1");
    String hex = ofc.listReport(report, VALID_FROM, null);

    ApiHarness.Answer answer;
    try (LogCapture logs = new LogCapture()) {
      answer = build(token, body("\"purpose\":\"" + PURPOSE + "\"", policyById()));

      assertThat(answer.status()).as(text(answer)).isEqualTo(200);
      ILoggingEvent decided = logs.single("evaluation.decided");
      assertThat(decided.getKeyValuePairs().toString()).contains("kind=\"built\"");
      String searched = logs.events("discovery.searched").toString();
      assertThat(logs.events("discovery.searched")).isNotEmpty();
      assertThat(searched).doesNotContain("data.city.example", "ofc.test");
    }
    JsonNode body = answer.json();
    assertThat(body.propertyNames()).containsExactly("decision", "request", "record");
    JsonNode decision = body.path("decision");
    assertThat(decision.path("result").asString()).isEqualTo("FIT");
    assertThat(decision.path("limitations").get(0).asString())
        .startsWith("Evidence set discovered by the evaluator");
    JsonNode request = body.path("request");
    assertThat(request.path("purpose").asString()).isEqualTo(PURPOSE);
    assertThat(request.path("profile").path("id").asString()).isEqualTo(appendix.profileRef().id());
    assertThat(request.path("trustPolicy").path("digest").path("value").asString())
        .isEqualTo(Appendix.sha(appendix.policy).value());
    assertThat(request.path("reportResources").get(0).path("id").asString())
        .isEqualTo(ofc.base() + "artifacts/sha256/" + hex);
    JsonNode discovery = body.path("record").path("discovery");
    assertThat(discovery.path("profile").path("by").asString()).isEqualTo("purpose");
    assertThat(discovery.path("profile").path("purpose").asString()).isEqualTo(PURPOSE);
    JsonNode reports = discovery.path("reports");
    assertThat(reports.path("listed").asInt()).isEqualTo(1);
    assertThat(reports.path("pinned").asInt()).isEqualTo(1);
    assertThat(reports.path("pages").asInt()).isEqualTo(1);
    assertThat(reports.path("stopped").asBoolean()).isFalse();
    assertThat(reports.path("searchedAt").asString()).isEqualTo("2026-11-28T12:00:05Z");
    assertThat(budget.used()).isZero();

    // AC-25: the returned request, posted as a supplied request
    byte[] jcs = ApiHarness.JSON.writeValueAsBytes(request);
    ApiHarness.Answer again = api.post(EVALUATIONS, EVALUATIONS, token, "application/json", jcs);
    assertThat(again.status()).as(text(again)).isEqualTo(200);
    assertThat(again.json().path("decision").path("result").asString()).isEqualTo("FIT");
    assertThat(again.json().path("record").has("discovery")).isFalse();

    String scraped = scrape();
    assertThat(scraped)
        .contains("ova_discovery_searches_total{result=\"ok\",target=\"profiles\"}")
        .contains("ova_discovery_searches_total{result=\"ok\",target=\"reports\"}");
  }

  // --- PROJ-16: later-page evidence and its replay ---------------------------------------------

  private static final String NEGATIVE = "https://validator.example/reports/negative";

  /** Two passing reports on the first page; on the second the negative one, if any, and another. */
  private static @Nullable String listOverTwoPages(boolean withNegative) {
    ofc.pageSize = 2;
    ofc.listReport(appendix.report("https://validator.example/reports/p1"), VALID_FROM, null);
    ofc.listReport(appendix.report("https://validator.example/reports/p2"), VALID_FROM, null);
    String hex =
        withNegative
            ? ofc.listReport(
                appendix.report(NEGATIVE, "900", "1000", "0.900", appendix.signer),
                VALID_FROM,
                null)
            : null;
    ofc.listReport(appendix.report("https://validator.example/reports/p3"), VALID_FROM, null);
    return hex;
  }

  /** The answer of a build that read two pages. */
  private static JsonNode builtFromTwoPages(String token) {
    ApiHarness.Answer answer = build(token, body(pinnedProfile(), policyById()));
    assertThat(answer.status()).as(text(answer)).isEqualTo(200);
    JsonNode body = answer.json();
    assertThat(body.path("record").path("discovery").path("reports").path("pages").asInt())
        .isEqualTo(2);
    return body;
  }

  private static JsonNode requirement(JsonNode decision, String id) {
    for (JsonNode requirement : decision.path("requirementResults")) {
      if (requirement.path("id").asString().equals(id)) {
        return requirement;
      }
    }
    throw new AssertionError("no requirement " + id + " in " + decision);
  }

  private static ObjectNode traceOf(JsonNode requirement, String report) {
    for (JsonNode entry : requirement.path("acceptedTrace")) {
      if (entry.path("report").asString().equals(report)) {
        return (ObjectNode) entry;
      }
    }
    throw new AssertionError("no accepted trace of " + report + " in " + requirement);
  }

  /** PROJ-11, AC-25: equal but for {@code id}, {@code decidedAt} and the first limitation. */
  private static void assertSameDecision(JsonNode replayed, JsonNode built) {
    assertThat(comparable(replayed)).isEqualTo(comparable(built));
  }

  private static ObjectNode comparable(JsonNode decision) {
    ObjectNode copy = (ObjectNode) decision.deepCopy();
    assertThat(copy.remove("id")).isNotNull();
    assertThat(copy.remove("decidedAt")).isNotNull();
    assertThat(((ArrayNode) copy.path("limitations")).remove(0)).isNotNull();
    return copy;
  }

  @Test
  void proj16Ac2ANegativeReportOnALaterPageTurnsFitIntoNotAssessable() {
    String org = org();
    publish(org, appendix.policy);
    String token = evaluator(org);

    listOverTwoPages(false);
    JsonNode without = builtFromTwoPages(token);
    assertThat(without.path("decision").path("result").asString()).isEqualTo("FIT");
    assertThat(without.path("request").path("reportResources")).hasSize(3);

    ofc.reports.clear();
    String negative = listOverTwoPages(true);
    JsonNode with = builtFromTwoPages(token);

    JsonNode decision = with.path("decision");
    assertThat(decision.path("result").asString()).isEqualTo("NOT_ASSESSABLE");
    assertThat(with.path("request").path("reportResources")).hasSize(4);
    assertThat(with.path("request").path("reportResources"))
        .filteredOn(pin -> pin.path("digest").path("value").asString().equals(negative))
        .singleElement()
        .extracting(pin -> pin.path("id").asString())
        .isEqualTo(ofc.base() + "artifacts/sha256/" + negative);
    JsonNode affected = requirement(decision, "height-completeness");
    assertThat(affected.path("outcome").asString()).isEqualTo("CONFLICT");
    assertThat(affected.path("reasons").valueStream().map(JsonNode::asString))
        .containsExactly("CONFLICTING_EVIDENCE");
    assertThat(traceOf(affected, NEGATIVE).path("predicate").asString()).isEqualTo("FAIL");
    assertThat(requirement(decision, "schema").path("outcome").asString()).isEqualTo("PASS");
  }

  @Test
  void proj16Ac3AndAc4TheReplayOfAMultiPageBuildGivesTheWholeDecisionAgain() {
    String org = org();
    publish(org, appendix.policy);
    String token = evaluator(org);
    listOverTwoPages(true);
    JsonNode body = builtFromTwoPages(token);
    JsonNode built = body.path("decision");
    byte[] jcs =
        Jcs.write(OffJson.parse(ApiHarness.JSON.writeValueAsBytes(body.path("request"))).value())
            .value();
    assertThat(built.path("request").path("digest").path("value").asString())
        .isEqualTo(Appendix.sha(jcs).value());

    ApiHarness.Answer answer = api.post(EVALUATIONS, EVALUATIONS, token, "application/json", jcs);

    assertThat(answer.status()).as(text(answer)).isEqualTo(200);
    JsonNode replayed = answer.json().path("decision");
    assertThat(replayed.path("limitations").get(0).asString())
        .isEqualTo("Submitted-only evidence set; no discovery was performed.");
    assertSameDecision(replayed, built);

    // AC-4: a change to one trace entry alone is noticed, though the result stays the same
    JsonNode changed = replayed.deepCopy();
    traceOf(requirement(changed, "height-completeness"), NEGATIVE).put("predicate", "PASS");
    assertThat(changed.path("result")).isEqualTo(built.path("result"));
    assertThatThrownBy(() -> assertSameDecision(changed, built)).isInstanceOf(AssertionError.class);
  }

  @Test
  void proj16Ec1ALaterPageThatCannotBeReadIs503WithoutADecision() {
    String org = org();
    publish(org, appendix.policy);
    listOverTwoPages(true);
    ofc.override(
        "/ofc/v1/reports?assetId=https%3A%2F%2Fdata.city.example%2Fbuildings"
            + "&withdrawn=include&limit=1000&cursor=c%3D2",
        StubOfc.Canned.of(500, "{}"));

    ApiHarness.Answer answer = build(evaluator(org), body(pinnedProfile(), policyById()));

    assertThat(answer.status()).as(text(answer)).isEqualTo(503);
    assertThat(answer.code()).isEqualTo("OFC_UNAVAILABLE");
    assertThat(answer.header("Retry-After")).isEqualTo(BuildApi.RETRY_AFTER_OFC);
    assertThat(answer.json().has("decision")).isFalse();
  }

  @Test
  void ec1NoReportIsListedAndTheDecisionIsStillAnswered() {
    String org = org();
    publish(org, appendix.policy);

    ApiHarness.Answer answer = build(evaluator(org), body(pinnedProfile(), policyById()));

    assertThat(answer.status()).as(text(answer)).isEqualTo(200);
    JsonNode body = answer.json();
    assertThat(body.path("request").path("reportResources")).isEmpty();
    JsonNode discovery = body.path("record").path("discovery");
    assertThat(discovery.path("reports").path("listed").asInt()).isZero();
    assertThat(discovery.path("reports").path("pinned").asInt()).isZero();
    assertThat(discovery.path("profile").path("by").asString()).isEqualTo("pinned");
    assertThat(body.path("decision").path("result").asString()).isNotEqualTo("FIT");
  }

  @Test
  void ac12AProfileThatIsNotAFitnessProfileIsBuildInvalid() {
    String org = org();
    publish(org, appendix.policy);
    byte[] notAProfile = "{\"type\":\"Something\"}".getBytes(StandardCharsets.UTF_8);
    String hex = ofc.put(notAProfile);
    String profile =
        "\"profile\":{\"id\":\"https://profiles.example.org/odd.json\","
            + "\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
            + hex
            + "\"}}";

    ApiHarness.Answer answer = build(evaluator(org), body(profile, policyById()));

    assertThat(answer.status()).as(text(answer)).isEqualTo(422);
    assertThat(answer.code()).isEqualTo("BUILD_INVALID");
    assertThat(answer.json().path("violations")).isNotEmpty();
  }
}
