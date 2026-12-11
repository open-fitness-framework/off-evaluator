package org.openfitnessframework.off.evaluator.server.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.openfitnessframework.off.evaluator.server.TestGateway.claims;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import io.javalin.Javalin;
import io.prometheus.metrics.expositionformats.PrometheusTextFormatWriter;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.jose.SoftwareSigner;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.Evaluator;
import org.openfitnessframework.off.evaluator.build.BuildPolicies;
import org.openfitnessframework.off.evaluator.build.OfcDiscovery;
import org.openfitnessframework.off.evaluator.build.OpenTrustPolicies;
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
import org.openfitnessframework.off.evaluator.policy.OpenTrust;
import org.openfitnessframework.off.evaluator.policy.PolicyStore;
import org.openfitnessframework.off.evaluator.resolve.Resolver;
import org.openfitnessframework.off.evaluator.resolve.ResolverSettings;
import org.openfitnessframework.off.evaluator.resolve.StoreTrustPolicies;
import org.openfitnessframework.off.evaluator.server.Appendix;
import org.openfitnessframework.off.evaluator.server.JsonStubs;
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

/**
 * PROJ-12 AC-25: the service path of open trust through {@code POST /v1/evaluations:build}, with an
 * in-process stub OFC and issuer JWKS served over TLS by a stub whose CA, certificate and keys are
 * made at test time. Every answer is validated against the API.
 */
class OpenTrustApiTest {

  private static final Instant NOW = Instant.parse("2026-11-28T12:00:05Z");
  private static final String BUILD = "/v1/evaluations:build";
  private static final String EVALUATIONS = "/v1/evaluations";
  private static final String VERSIONS = "/v1/policies/versions";
  private static final String RETIRE = "/v1/policies/sha256/{hex}/retire";
  private static final String VALID_FROM = "2026-11-02T10:00:00Z";
  private static final String ISSUER_HOST = JsonStubs.HOST;
  private static final HostResolver LOOPBACK = host -> List.of(InetAddress.getLoopbackAddress());

  @TempDir static Path folder;
  @TempDir static Path tlsDir;

  private static EmbeddedPostgres postgres;
  private static TestGateway gateway;
  private static StubOfc ofc;
  private static JsonStubs.Stub issuers;
  private static Javalin app;
  private static ApiHarness api;
  private static Appendix appendix;
  private static OvaMetrics metrics;

  @BeforeAll
  static void start() throws Exception {
    postgres = EmbeddedPostgres.start();
    new DatabaseMigrator().migrate(TestDatabase.settings(postgres));
    gateway = new TestGateway();
    ofc = new StubOfc();
    Path caFile = tlsDir.resolve("ca.pem");
    issuers = new JsonStubs.Stub(JsonStubs.httpsServer(caFile));
    FetchRules rules =
        FetchRules.of(List.of("ofc.test", ISSUER_HOST), FetchRules.readCertificates(caFile));
    appendix = new Appendix();
    Files.write(folder.resolve("completeness.json"), appendix.completeness);
    Files.write(folder.resolve("conformity.json"), appendix.conformity);
    SupportedSet definitions = DefinitionFolder.read(folder);
    MutableClock clock = new MutableClock(NOW);
    PolicyStore store = new PolicyStore(postgres.getPostgresDatabase(), clock, UUID::randomUUID);
    FetchLocation base = FetchLocation.base(ofc.base(), rules);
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
        new Resolver(settings, rules, LOOPBACK, new StoreTrustPolicies(store), clock);
    EvaluationService service =
        new EvaluationService(
            resolver,
            new StorePolicyAuthority(store),
            definitions,
            new Evaluator("https://ova.test/ova", "9.9.9"),
            Clock.fixed(NOW, ZoneOffset.UTC),
            UUID::randomUUID);
    ByteBudget budget = new ByteBudget(4_000_000, Duration.ofMillis(300));
    metrics = new OvaMetrics("9.9.9", "abc");
    OfcDiscovery discovery =
        new OfcDiscovery(base, rules, LOOPBACK, Duration.ofSeconds(10), clock, metrics);
    BuildApi builds =
        new BuildApi(
            new RequestBuilder(
                service,
                resolver,
                BuildPolicies.store(store),
                discovery,
                clock,
                new OpenTrust(rules, LOOPBACK),
                OpenTrustPolicies.store(store),
                metrics),
            budget,
            clock,
            UUID::randomUUID,
            metrics);
    GatewaySettings gatewaySettings = SignedInApiTest.settings(gateway);
    GatewayKeys keys =
        new GatewayKeys(
            gatewaySettings.jwksUrl(),
            gatewaySettings.jwksMaxAge(),
            new Fetcher(FetchRules.of(List.of("127.0.0.1"), List.of())),
            clock);
    app =
        OvaServer.create(
                0,
                () -> true,
                OpenApiDocument.loadAsJson(),
                new SignedInApi(
                    new TokenVerifier(gatewaySettings, keys, clock),
                    store,
                    ProblemCatalogue.load(),
                    new EvaluationApi(service, budget, 200_000, metrics),
                    null,
                    builds))
            .start();
    api = new ApiHarness(app);
  }

  @AfterAll
  static void stop() throws IOException {
    app.stop();
    ofc.close();
    issuers.close();
    gateway.close();
    postgres.close();
  }

  @BeforeEach
  void freshOfc() {
    ofc.reset();
    ofc.put(appendix.profile);
  }

  // --- helpers ---------------------------------------------------------------------------------

  /** An issuer served by the TLS stub, with one signing key; nothing is committed. */
  private record Issuer(String uri, String kid, ECKey key) {
    static Issuer serve() throws Exception {
      String name = UUID.randomUUID().toString();
      String uri = "https://" + ISSUER_HOST + ":" + issuers.port() + "/issuers/" + name;
      String kid = "https://" + ISSUER_HOST + "/issuers/" + name + "#key-1";
      ECKey key =
          new ECKeyGenerator(Curve.P_256)
              .keyID(kid)
              .algorithm(JWSAlgorithm.ES256)
              .keyUse(KeyUse.SIGNATURE)
              .generate();
      issuers.serve("/issuers/" + name, "{\"keys\":[" + key.toPublicJWK().toJSONString() + "]}");
      return new Issuer(uri, kid, key);
    }

    String listReport(String id) throws Exception {
      SoftwareSigner signer = SoftwareSigner.fromPkcs8(key.toECPrivateKey().getEncoded());
      byte[] report = Appendix.report(id, uri, kid, signer);
      return ofc.listReport(report, VALID_FROM, null, uri);
    }
  }

  private static String org() {
    return "org-" + UUID.randomUUID();
  }

  private static String token(String org, List<String> roles) {
    return gateway.es256(claims(NOW, "alice", org, roles));
  }

  private static String pinnedProfile() {
    ArtifactRef ref = appendix.profileRef();
    return "\"profile\":{\"id\":\""
        + ref.id()
        + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
        + ref.digest().value()
        + "\"}}";
  }

  private static byte[] body(String... members) {
    return ("{\"subject\":{\"assetId\":\"https://data.city.example/buildings\","
            + "\"representationId\":\"https://data.city.example/buildings/geopackage\","
            + "\"snapshotId\":\"https://data.city.example/buildings/snapshots/2026-11-01\","
            + "\"digestKind\":\"content\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":"
            + "\"94cb6a728b545adccb461ebb4f34088002a6dd57160f4e8203c07e1f11ad0df6\"}},"
            + String.join(",", members)
            + ",\"evaluatedAt\":\"2026-11-28T12:00:00Z\""
            + ",\"id\":\"https://city.example/evaluations/open-1\"}")
        .getBytes(StandardCharsets.UTF_8);
  }

  private static ApiHarness.Answer build(String token) {
    return api.post(
        BUILD, BUILD, token, "application/json", body(pinnedProfile(), "\"trust\":\"open\""));
  }

  private static String text(ApiHarness.Answer answer) {
    return new String(answer.bytes(), StandardCharsets.UTF_8);
  }

  private static JsonNode versions(String token) {
    ApiHarness.Answer answer =
        api.get(
            VERSIONS,
            VERSIONS + "?id=" + URLEncoder.encode(OpenTrust.POLICY_ID, StandardCharsets.UTF_8),
            token);
    assertThat(answer.status()).as(text(answer)).isEqualTo(200);
    return answer.json().path("items");
  }

  private static String scrape() throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    PrometheusTextFormatWriter.create().write(out, metrics.registry().scrape());
    return out.toString(StandardCharsets.UTF_8);
  }

  private static List<String> strings(JsonNode array) {
    List<String> out = new ArrayList<>();
    array.forEach(n -> out.add(n.asString()));
    return out;
  }

  // --- AC-13 to AC-17, AC-21, AC-22: FIT, stored, listed, reused, re-run -----------------------

  @Test
  void anOpenTrustBuildIsFitStoresTheVersionReusesItAndReRuns() throws Exception {
    String org = org();
    String evaluate = token(org, List.of("ova:evaluate"));
    Issuer issuer = Issuer.serve();
    issuer.listReport("https://validator.example/reports/open-1");

    ApiHarness.Answer first;
    try (LogCapture logs = new LogCapture()) {
      first = build(evaluate);

      assertThat(first.status()).as(text(first)).isEqualTo(200);
      // AC-21: counts only, no issuer URI or kid; the stored version is a policy change
      String generated = logs.single("open-trust.generated").getKeyValuePairs().toString();
      assertThat(generated)
          .contains(
              "policy=\"stored\"", "issuers=\"1\"", "trusted=\"1\"", "leftOut=\"0\"", "keys=\"1\"")
          .doesNotContain(ISSUER_HOST);
      String change = logs.single("policy.change").getKeyValuePairs().toString();
      assertThat(change).contains("action=\"generated\"", "sub=\"alice\"");
    }
    JsonNode body = first.json();
    JsonNode decision = body.path("decision");
    assertThat(decision.path("result").asString()).isEqualTo("FIT");
    // AC-14: the discovery line followed by the open-trust sentence, one line
    String statement = decision.path("limitations").get(0).asString();
    assertThat(statement)
        .startsWith("Evidence set discovered by the evaluator")
        .endsWith(RequestBuilder.OPEN_TRUST_SENTENCE)
        .doesNotContain("\n");
    // AC-13: the request pins the generated policy
    JsonNode pinned = body.path("request").path("trustPolicy");
    assertThat(pinned.path("id").asString()).isEqualTo(OpenTrust.POLICY_ID);
    // AC-15, AC-16
    JsonNode record = body.path("record");
    assertThat(record.path("trustPolicy").path("kind").asString()).isEqualTo("generated");
    assertThat(record.path("trustPolicy").path("state").asString()).isEqualTo("authorized");
    JsonNode openTrust = record.path("openTrust");
    assertThat(openTrust.path("policy").asString()).isEqualTo("stored");
    assertThat(openTrust.path("issuers")).hasSize(1);
    assertThat(openTrust.path("issuers").get(0).path("issuer").asString()).isEqualTo(issuer.uri());
    assertThat(openTrust.path("issuers").get(0).path("trusted").asBoolean()).isTrue();
    assertThat(openTrust.path("issuers").get(0).path("keys").asInt()).isEqualTo(1);
    assertThat(openTrust.path("notes")).isEmpty();

    // AC-13: listed with kind generated, read like any version
    JsonNode listed = versions(evaluate);
    assertThat(listed).hasSize(1);
    assertThat(listed.get(0).path("kind").asString()).isEqualTo("generated");
    String hex = pinned.path("digest").path("value").asString();
    assertThat(listed.get(0).path("digest").path("value").asString()).isEqualTo(hex);
    ApiHarness.Answer content =
        api.get(
            "/v1/policies/sha256/{hex}/content",
            "/v1/policies/sha256/" + hex + "/content",
            evaluate);
    assertThat(content.status()).isEqualTo(200);
    assertThat(Appendix.sha(content.bytes()).value()).isEqualTo(hex);

    // AC-11: the same build again reuses the version
    ApiHarness.Answer second;
    try (LogCapture logs = new LogCapture()) {
      second = build(evaluate);
      assertThat(logs.events("policy.change")).isEmpty();
      assertThat(logs.single("open-trust.generated").getKeyValuePairs().toString())
          .contains("policy=\"reused\"");
    }
    assertThat(second.status()).as(text(second)).isEqualTo(200);
    assertThat(second.json().path("record").path("openTrust").path("policy").asString())
        .isEqualTo("reused");
    assertThat(second.json().path("request")).isEqualTo(body.path("request"));
    assertThat(versions(evaluate)).hasSize(1);

    // AC-17: the returned request, posted as a supplied request
    byte[] jcs = ApiHarness.JSON.writeValueAsBytes(body.path("request"));
    ApiHarness.Answer again = api.post(EVALUATIONS, EVALUATIONS, evaluate, "application/json", jcs);
    assertThat(again.status()).as(text(again)).isEqualTo(200);
    JsonNode rerun = again.json().path("decision");
    assertThat(rerun.path("result").asString()).isEqualTo("FIT");
    List<String> builtLimits = strings(decision.path("limitations"));
    List<String> rerunLimits = strings(rerun.path("limitations"));
    assertThat(rerunLimits.subList(1, rerunLimits.size()))
        .isEqualTo(builtLimits.subList(1, builtLimits.size()));
    assertThat(again.json().path("record").path("trustPolicy").path("kind").asString())
        .isEqualTo("generated");
    assertThat(again.json().path("record").has("openTrust")).isFalse();

    // AC-22
    assertThat(scrape())
        .contains("ova_open_trust_policies_total{result=\"stored\"}")
        .contains("ova_open_trust_policies_total{result=\"reused\"}")
        .contains("ova_open_trust_issuers_total{outcome=\"trusted\"}")
        .contains("trust=\"open\"");
  }

  // --- AC-8, AC-16: no issuer left ---------------------------------------------------------------

  @Test
  void noIssuerLeftIsOpenTrustNoIssuerWithEveryIssuerAndItsCode() throws Exception {
    String org = org();
    String evaluate = token(org, List.of("ova:evaluate"));
    Issuer good = Issuer.serve();
    String missing = "https://" + ISSUER_HOST + ":" + issuers.port() + "/issuers/missing";
    SoftwareSigner signer = SoftwareSigner.fromPkcs8(good.key().toECPrivateKey().getEncoded());
    ofc.listReport(
        Appendix.report("https://validator.example/reports/m", missing, good.kid(), signer),
        VALID_FROM,
        null,
        missing);
    // the OFC's listing names the issuer (AC-2), whatever the report says
    ofc.listReport(
        Appendix.report("https://validator.example/reports/h", good.uri(), good.kid(), signer),
        VALID_FROM,
        null,
        "http://plain.example/issuer");

    ApiHarness.Answer answer;
    try (LogCapture logs = new LogCapture()) {
      answer = build(evaluate);
      assertThat(logs.single("open-trust.generated").getKeyValuePairs().toString())
          .contains("policy=\"refused\"");
    }

    assertThat(answer.status()).as(text(answer)).isEqualTo(422);
    assertThat(answer.code()).isEqualTo("OPEN_TRUST_NO_ISSUER");
    JsonNode listed = answer.json().path("issuers");
    assertThat(listed).hasSize(2);
    // sorted by URI in byte order
    assertThat(listed.get(0).path("issuer").asString()).isEqualTo("http://plain.example/issuer");
    assertThat(listed.get(0).path("trusted").asBoolean()).isFalse();
    assertThat(listed.get(0).path("code").asString()).isEqualTo("ISSUER_NOT_HTTPS");
    assertThat(listed.get(1).path("issuer").asString()).isEqualTo(missing);
    assertThat(listed.get(1).path("code").asString()).isEqualTo("JWKS_UNAVAILABLE");
    assertThat(listed.get(1).path("cause").asString()).isEqualTo("status");
    assertThat(versions(evaluate)).isEmpty();
    assertThat(scrape()).contains("ova_open_trust_policies_total{result=\"refused\"}");
  }

  // --- AC-12: a retired version blocks exactly that content --------------------------------------

  @Test
  void aRetiredIdenticalVersionIsOpenTrustRetired() throws Exception {
    String org = org();
    String evaluate = token(org, List.of("ova:evaluate"));
    Issuer issuer = Issuer.serve();
    issuer.listReport("https://validator.example/reports/r");
    ApiHarness.Answer first = build(evaluate);
    assertThat(first.status()).as(text(first)).isEqualTo(200);
    String hex =
        first.json().path("request").path("trustPolicy").path("digest").path("value").asString();
    ApiHarness.Answer retire =
        api.post(
            RETIRE,
            "/v1/policies/sha256/" + hex + "/retire",
            token(org, List.of("ova:policy-admin")),
            null,
            null);
    assertThat(retire.status()).as(text(retire)).isEqualTo(200);

    ApiHarness.Answer answer = build(evaluate);

    assertThat(answer.status()).as(text(answer)).isEqualTo(422);
    assertThat(answer.code()).isEqualTo("OPEN_TRUST_RETIRED");
    assertThat(answer.json().path("digest").path("value").asString()).isEqualTo(hex);
    assertThat(answer.json().path("digest").path("algorithm").asString()).isEqualTo("sha-256");
    assertThat(versions(evaluate)).hasSize(1);
  }

  // --- AC-1 ------------------------------------------------------------------------------------

  @Test
  void trustAndTrustPolicyTogetherOrAnotherValueAreBuildInvalid() {
    String evaluate = token(org(), List.of("ova:evaluate"));
    ApiHarness.Answer both =
        api.post(
            BUILD,
            BUILD,
            evaluate,
            "application/json",
            body(
                pinnedProfile(),
                "\"trust\":\"open\"",
                "\"trustPolicy\":{\"id\":\"" + Appendix.POLICY_ID + "\"}"));
    assertThat(both.status()).isEqualTo(422);
    assertThat(both.code()).isEqualTo("BUILD_INVALID");
    assertThat(both.json().path("violations").toString()).contains("CONFLICTING_MEMBER", "/trust");

    ApiHarness.Answer other =
        api.post(
            BUILD,
            BUILD,
            evaluate,
            "application/json",
            body(pinnedProfile(), "\"trust\":\"curated\""));
    assertThat(other.code()).isEqualTo("BUILD_INVALID");
    assertThat(other.json().path("violations").toString()).contains("INVALID_VALUE", "/trust");
    assertThat(ofc.targets).isEmpty();
  }
}
