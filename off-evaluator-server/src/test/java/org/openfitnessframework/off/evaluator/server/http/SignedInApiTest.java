package org.openfitnessframework.off.evaluator.server.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.openfitnessframework.off.evaluator.server.TestGateway.claims;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.util.Base64URL;
import io.javalin.Javalin;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.evaluator.db.DatabaseMigrator;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;
import org.openfitnessframework.off.evaluator.fetch.Fetcher;
import org.openfitnessframework.off.evaluator.policy.PolicyStore;
import org.openfitnessframework.off.evaluator.server.MutableClock;
import org.openfitnessframework.off.evaluator.server.TestDatabase;
import org.openfitnessframework.off.evaluator.server.TestGateway;
import org.openfitnessframework.off.evaluator.server.TestPolicies;
import org.openfitnessframework.off.evaluator.server.gateway.GatewayKeys;
import org.openfitnessframework.off.evaluator.server.gateway.GatewaySettings;
import org.openfitnessframework.off.evaluator.server.gateway.TokenVerifier;
import org.openfitnessframework.off.evaluator.server.logging.JsonLineEncoder;
import org.postgresql.ds.PGSimpleDataSource;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/** The signed-in API over HTTP (PROJ-5), every answer validated against {@code openapi.yaml}. */
class SignedInApiTest {

  private static final Instant NOW = Instant.parse("2026-12-09T10:00:00Z");
  private static final String BOTH = "ova:evaluate ova:policy-admin";
  private static final String P = "https://org.example/policies/";

  private static final String CALLER = "/v1/caller";
  private static final String POLICIES = "/v1/policies";
  private static final String VERSIONS = "/v1/policies/versions";
  private static final String VERSION = "/v1/policies/sha256/{hex}";
  private static final String CONTENT = "/v1/policies/sha256/{hex}/content";
  private static final String RETIRE = "/v1/policies/sha256/{hex}/retire";
  private static final String DIFF = "/v1/policies/sha256/{hex}/diff";

  private static EmbeddedPostgres postgres;
  private static TestGateway gateway;
  private static MutableClock clock;
  private static Javalin app;
  private static ApiHarness api;

  @BeforeAll
  static void start() throws IOException {
    postgres = EmbeddedPostgres.start();
    new DatabaseMigrator().migrate(TestDatabase.settings(postgres));
    gateway = new TestGateway();
    clock = new MutableClock(NOW);
    app =
        server(
            gateway,
            clock,
            new PolicyStore(postgres.getPostgresDatabase(), clock, UUID::randomUUID));
    api = new ApiHarness(app);
  }

  @AfterAll
  static void stop() throws IOException {
    app.stop();
    gateway.close();
    postgres.close();
  }

  static GatewaySettings settings(TestGateway gateway) {
    return new GatewaySettings(
        TestGateway.ISSUER,
        TestGateway.AUDIENCE,
        gateway.jwksUrl(),
        "roles",
        "org",
        "ova:evaluate",
        "ova:policy-admin",
        Duration.ofHours(1));
  }

  static Javalin server(TestGateway gateway, MutableClock clock, PolicyStore store) {
    GatewaySettings settings = settings(gateway);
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
                new TokenVerifier(settings, keys, clock), store, ProblemCatalogue.load()))
        .start();
  }

  private static String org() {
    return "org-" + UUID.randomUUID();
  }

  private static String token(String org, @org.jspecify.annotations.Nullable Object roles) {
    return gateway.es256(claims(NOW, "alice", org, roles));
  }

  private static String admin(String org) {
    return token(org, BOTH);
  }

  private static String evaluator(String org) {
    return token(org, List.of("ova:evaluate"));
  }

  private static String path(String template, String hex) {
    return template.replace("{hex}", hex);
  }

  private static String publish(String token, byte[] bytes) {
    ApiHarness.Answer answer = api.post(POLICIES, POLICIES, token, "application/json", bytes);
    assertThat(answer.status())
        .as(new String(answer.bytes(), StandardCharsets.UTF_8))
        .isEqualTo(201);
    return answer.json().path("digest").path("value").asString();
  }

  private static String q(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  // --- caller and token checks --------------------------------------------------------------

  @Test
  void ac11TheCallerShowsSubOrganisationAndRoles() {
    String org = org();
    JsonNode both = api.get(CALLER, CALLER, token(org, BOTH)).json();
    assertThat(both.path("sub").asString()).isEqualTo("alice");
    assertThat(both.path("organisation").asString()).isEqualTo(org);
    assertThat(both.path("roles").path("evaluate").asBoolean()).isTrue();
    assertThat(both.path("roles").path("policyAdmin").asBoolean()).isTrue();

    ApiHarness.Answer none = api.get(CALLER, CALLER, token(org, null));
    assertThat(none.status()).isEqualTo(200);
    assertThat(none.json().path("roles").path("evaluate").asBoolean()).isFalse();
    assertThat(none.json().path("roles").path("policyAdmin").asBoolean()).isFalse();

    JsonNode rsa =
        api.get(CALLER, CALLER, gateway.rs256(claims(NOW, "bob", org, List.of("ova:evaluate"))))
            .json();
    assertThat(rsa.path("sub").asString()).isEqualTo("bob");
    assertThat(rsa.path("roles").path("evaluate").asBoolean()).isTrue();
    assertThat(rsa.path("roles").path("policyAdmin").asBoolean()).isFalse();
  }

  @Test
  void ac5RolesFromArraysOrSpaceSeparatedStringsMatchExactly() {
    String org = org();
    record Case(Object roles, boolean evaluate, boolean admin) {}
    for (Case c :
        List.of(
            new Case("ova:evaluate ova:policy-admin", true, true),
            new Case("ova:evaluate  ova:policy-admin", true, true),
            new Case(List.of("ova:evaluate"), true, false),
            new Case("ova:evaluate-x", false, false),
            new Case(List.of("ova:evaluate ova:policy-admin"), false, false),
            new Case(List.of(1, true, "ova:policy-admin"), false, true),
            new Case(42, false, false),
            new Case(Map.of("ova:evaluate", true), false, false))) {
      JsonNode roles = api.get(CALLER, CALLER, token(org, c.roles())).json().path("roles");
      assertThat(roles.path("evaluate").asBoolean()).as(c.toString()).isEqualTo(c.evaluate());
      assertThat(roles.path("policyAdmin").asBoolean()).as(c.toString()).isEqualTo(c.admin());
    }
  }

  @Test
  void ac3ValidTokensWithinTheRules() {
    String org = org();
    Map<String, Object> audArray = claims(NOW, "alice", org, BOTH);
    audArray.put("aud", List.of("other", TestGateway.AUDIENCE));
    Map<String, Object> lateButTolerated = claims(NOW, "alice", org, BOTH);
    lateButTolerated.put("exp", NOW.getEpochSecond() - 59);
    Map<String, Object> earlyButTolerated = claims(NOW, "alice", org, BOTH);
    earlyButTolerated.put("nbf", NOW.getEpochSecond() + 59);
    Map<String, Object> fractional = claims(NOW, "alice", org, BOTH);
    fractional.put("exp", NOW.getEpochSecond() + 0.5);
    Map<String, Object> longNames = claims(NOW, "s".repeat(255), "o".repeat(255), BOTH);
    for (String token :
        List.of(
            gateway.es256(audArray),
            gateway.es256(lateButTolerated),
            gateway.es256(earlyButTolerated),
            gateway.es256(fractional),
            gateway.es256(longNames),
            // other header members are ignored; a header just under 8 KiB fits
            gateway.es256(
                claims(NOW, "alice", org, BOTH),
                h ->
                    h.type(com.nimbusds.jose.JOSEObjectType.JWT)
                        .customParam("pad", "x".repeat(8000))))) {
      assertThat(api.get(CALLER, CALLER, token).status()).isEqualTo(200);
    }
  }

  @Test
  void ac4EveryRefusalIsTheSame401AndTheTokenIsNeverLogged() {
    String org = org();
    ListAppender<ILoggingEvent> logs = new ListAppender<>();
    Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
    logs.start();
    root.addAppender(logs);
    List<String> tokens = new ArrayList<>();
    try {
      Map<String, String> refused = refusedTokens(org);
      JsonNode first = null;
      for (Map.Entry<String, String> entry : refused.entrySet()) {
        tokens.add(entry.getValue());
        ApiHarness.Answer answer = api.get(CALLER, CALLER, entry.getValue());
        assertThat(answer.status()).as(entry.getKey()).isEqualTo(401);
        assertThat(answer.header("WWW-Authenticate")).as(entry.getKey()).isEqualTo("Bearer");
        assertThat(answer.code()).isEqualTo("AUTHENTICATION_FAILED");
        if (first == null) {
          first = answer.json();
        }
        assertThat(answer.json()).as(entry.getKey()).isEqualTo(first);
      }
      ApiHarness.Answer missing = api.get(CALLER, CALLER, null);
      assertThat(missing.status()).isEqualTo(401);
      assertThat(missing.json()).isEqualTo(first);
      ApiHarness.Answer basic = api.send("GET", CALLER, CALLER, null, null, null);
      assertThat(basic.status()).isEqualTo(401);
    } finally {
      root.detachAppender(logs);
    }
    List<String> lines = logs.list.stream().map(JsonLineEncoder::line).toList();
    assertThat(lines)
        .anyMatch(l -> l.contains("\"event\":\"gateway.token.refused\",\"check\":\"expired\""));
    for (String line : lines) {
      for (String token : tokens) {
        String[] parts = token.split("\\.", -1);
        if (parts.length > 1 && parts[1].length() >= 20) {
          assertThat(line).doesNotContain(parts[1].substring(0, 20));
        }
      }
      assertThat(line).doesNotContain(org);
    }
  }

  private static Map<String, String> refusedTokens(String org) {
    Map<String, String> t = new java.util.LinkedHashMap<>();
    String valid = admin(org);
    String[] parts = valid.split("\\.", -1);
    Base64.Encoder b64 = Base64.getUrlEncoder().withoutPadding();
    String claims = parts[1];
    t.put("not a JWS", "abc");
    t.put("four parts", valid + ".x");
    t.put("bad base64", parts[0] + ".%%%." + parts[2]);
    t.put(
        "alg none",
        b64.encodeToString("{\"alg\":\"none\",\"kid\":\"ec-1\"}".getBytes(StandardCharsets.UTF_8))
            + "."
            + claims
            + ".AA");
    t.put(
        "HS256",
        b64.encodeToString("{\"alg\":\"HS256\",\"kid\":\"ec-1\"}".getBytes(StandardCharsets.UTF_8))
            + "."
            + claims
            + "."
            + parts[2]);
    t.put(
        "header not an object",
        b64.encodeToString("[1]".getBytes(StandardCharsets.UTF_8)) + "." + claims + "." + parts[2]);
    t.put(
        "claims not an object",
        parts[0]
            + "."
            + b64.encodeToString("\"x\"".getBytes(StandardCharsets.UTF_8))
            + "."
            + parts[2]);
    t.put(
        "crit",
        gateway.es256(
            claims(NOW, "alice", org, BOTH),
            h -> h.criticalParams(Set.of("exp")).customParam("exp", 1)));
    t.put(
        "jku",
        gateway.es256(
            claims(NOW, "alice", org, BOTH),
            h -> h.jwkURL(URI.create("https://evil.example/jwks"))));
    t.put(
        "jwk",
        gateway.es256(claims(NOW, "alice", org, BOTH), h -> h.jwk(gateway.ecKey().toPublicJWK())));
    t.put(
        "x5u",
        gateway.es256(
            claims(NOW, "alice", org, BOTH),
            h -> h.x509CertURL(URI.create("https://evil.example/c"))));
    t.put(
        "x5c",
        gateway.es256(
            claims(NOW, "alice", org, BOTH),
            h -> h.x509CertChain(List.of(new com.nimbusds.jose.util.Base64("AA")))));
    t.put(
        "header over 8 KiB",
        gateway.es256(
            claims(NOW, "alice", org, BOTH), h -> h.customParam("pad", "x".repeat(8200))));
    t.put(
        "no kid",
        TestGateway.sign(
            new JWSHeader.Builder(JWSAlgorithm.ES256).build(),
            claims(NOW, "alice", org, BOTH),
            gateway.ecKey()));
    t.put(
        "unknown kid",
        TestGateway.sign(
            new JWSHeader.Builder(JWSAlgorithm.ES256).keyID("other").build(),
            claims(NOW, "alice", org, BOTH),
            gateway.ecKey()));
    t.put(
        "kid of another algorithm",
        TestGateway.sign(
            new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(TestGateway.RSA_KID).build(),
            claims(NOW, "alice", org, BOTH),
            gateway.ecKey()));
    t.put(
        "tampered claims",
        parts[0]
            + "."
            + b64.encodeToString(
                new String(Base64.getUrlDecoder().decode(claims), StandardCharsets.UTF_8)
                    .replace("alice", "mallory")
                    .getBytes(StandardCharsets.UTF_8))
            + "."
            + parts[2]);
    t.put("short signature", parts[0] + "." + claims + "." + Base64URL.encode(new byte[63]));
    t.put(
        "signature of another key",
        parts[0]
            + "."
            + claims
            + "."
            + gateway.es256(claims(NOW, "x", org, BOTH)).split("\\.", -1)[2]);
    t.put("rs256 signature cut", gateway.rs256(claims(NOW, "alice", org, BOTH)).substring(0, 300));
    Map<String, Object> c;
    c = claims(NOW, "alice", org, BOTH);
    c.put("iss", "https://other.test");
    t.put("wrong iss", gateway.es256(c));
    c = claims(NOW, "alice", org, BOTH);
    c.remove("iss");
    t.put("no iss", gateway.es256(c));
    c = claims(NOW, "alice", org, BOTH);
    c.put("aud", "other");
    t.put("wrong aud", gateway.es256(c));
    c = claims(NOW, "alice", org, BOTH);
    c.put("aud", List.of("other"));
    t.put("aud array without it", gateway.es256(c));
    c = claims(NOW, "alice", org, BOTH);
    c.put("aud", 7);
    t.put("aud a number", gateway.es256(c));
    c = claims(NOW, "alice", org, BOTH);
    c.put("exp", NOW.getEpochSecond() - 60);
    t.put("expired", gateway.es256(c));
    c = claims(NOW, "alice", org, BOTH);
    c.remove("exp");
    t.put("no exp", gateway.es256(c));
    c = claims(NOW, "alice", org, BOTH);
    c.put("exp", "tomorrow");
    t.put("exp a string", gateway.es256(c));
    c = claims(NOW, "alice", org, BOTH);
    c.put("nbf", NOW.getEpochSecond() + 61);
    t.put("not yet valid", gateway.es256(c));
    c = claims(NOW, "alice", org, BOTH);
    c.put("nbf", "now");
    t.put("nbf a string", gateway.es256(c));
    t.put("sub erased", gateway.es256(claims(NOW, "erased:123", org, BOTH)));
    t.put("sub empty", gateway.es256(claims(NOW, "", org, BOTH)));
    t.put("sub 256", gateway.es256(claims(NOW, "s".repeat(256), org, BOTH)));
    c = claims(NOW, "alice", org, BOTH);
    c.put("sub", 5);
    t.put("sub a number", gateway.es256(c));
    c = claims(NOW, "alice", org, BOTH);
    c.remove("org");
    t.put("no org", gateway.es256(c));
    t.put("org empty", gateway.es256(claims(NOW, "alice", "", BOTH)));
    t.put("org 256", gateway.es256(claims(NOW, "alice", "o".repeat(256), BOTH)));
    c = claims(NOW, "alice", org, BOTH);
    c.put("org", List.of(org));
    t.put("org an array", gateway.es256(c));
    return t;
  }

  // --- permissions --------------------------------------------------------------------------

  @Test
  void ac12RolesDecideWhatACallerMayDo() {
    String org = org();
    String digest = publish(admin(org), TestPolicies.bytes(P + "roles", "1"));
    byte[] candidate = TestPolicies.bytes(P + "roles", "2");

    String none = token(org, null);
    String evaluate = evaluator(org);
    List<ApiHarness.Answer> forNone =
        List.of(
            api.get(POLICIES, POLICIES, none),
            api.get(VERSIONS, VERSIONS + "?id=" + q(P + "roles"), none),
            api.get(VERSION, path(VERSION, digest), none),
            api.get(CONTENT, path(CONTENT, digest), none),
            api.get(DIFF, path(DIFF, digest) + "?to=" + digest, none),
            api.post(DIFF, path(DIFF, digest), none, "application/json", candidate),
            api.post(POLICIES, POLICIES, none, "application/json", candidate),
            api.post(RETIRE, path(RETIRE, digest), none, null, null));
    for (ApiHarness.Answer answer : forNone) {
      assertThat(answer.status()).isEqualTo(403);
      assertThat(answer.code()).isEqualTo("ROLE_MISSING");
    }
    assertThat(api.get(POLICIES, POLICIES, evaluate).status()).isEqualTo(200);
    assertThat(api.get(VERSIONS, VERSIONS + "?id=" + q(P + "roles"), evaluate).status())
        .isEqualTo(200);
    assertThat(api.get(VERSION, path(VERSION, digest), evaluate).status()).isEqualTo(200);
    assertThat(api.get(CONTENT, path(CONTENT, digest), evaluate).status()).isEqualTo(200);
    assertThat(api.get(DIFF, path(DIFF, digest) + "?to=" + digest, evaluate).status())
        .isEqualTo(200);
    assertThat(api.post(DIFF, path(DIFF, digest), evaluate, "application/json", candidate).status())
        .isEqualTo(200);
    assertThat(api.post(POLICIES, POLICIES, evaluate, "application/json", candidate).code())
        .isEqualTo("ROLE_MISSING");
    assertThat(api.post(RETIRE, path(RETIRE, digest), evaluate, null, null).code())
        .isEqualTo("ROLE_MISSING");

    String adminOnly = token(org, List.of("ova:policy-admin"));
    assertThat(api.get(POLICIES, POLICIES, adminOnly).status()).isEqualTo(200);
    assertThat(api.post(POLICIES, POLICIES, adminOnly, "application/json", candidate).status())
        .isEqualTo(201);
    assertThat(api.post(RETIRE, path(RETIRE, digest), adminOnly, null, null).status())
        .isEqualTo(200);
  }

  @Test
  void ac13OrganisationsSeeNothingOfEachOther() {
    String a = org();
    String b = org();
    String digest = publish(admin(a), TestPolicies.bytes(P + "a", "1"));
    String unknown = TestPolicies.sha256("nothing");
    String tokenB = admin(b);

    ApiHarness.Answer foreign = api.get(VERSION, path(VERSION, digest), tokenB);
    ApiHarness.Answer nowhere = api.get(VERSION, path(VERSION, unknown), tokenB);
    assertThat(foreign.status()).isEqualTo(404);
    assertThat(foreign.json()).isEqualTo(nowhere.json());
    assertThat(api.get(CONTENT, path(CONTENT, digest), tokenB).code())
        .isEqualTo("POLICY_NOT_FOUND");
    assertThat(api.post(RETIRE, path(RETIRE, digest), tokenB, null, null).code())
        .isEqualTo("POLICY_NOT_FOUND");
    assertThat(api.get(DIFF, path(DIFF, digest) + "?to=" + digest, tokenB).code())
        .isEqualTo("POLICY_NOT_FOUND");
    assertThat(
            api.post(
                    DIFF,
                    path(DIFF, digest),
                    tokenB,
                    "application/json",
                    TestPolicies.bytes(P + "a", "2"))
                .code())
        .isEqualTo("POLICY_NOT_FOUND");
    assertThat(api.get(POLICIES, POLICIES, tokenB).json().path("items").size()).isZero();
    assertThat(
            api.get(VERSIONS, VERSIONS + "?id=" + q(P + "a"), tokenB).json().path("items").size())
        .isZero();
    // A still sees it, unretired
    assertThat(api.get(VERSION, path(VERSION, digest), admin(a)).json().path("retired").asBoolean())
        .isFalse();
  }

  @Test
  void ac14SubsOfChangeRecordsOnlyForPolicyAdministrators() {
    String org = org();
    String digest = publish(admin(org), TestPolicies.bytes(P + "subs", "1"));
    api.post(
        RETIRE, path(RETIRE, digest), gateway.es256(claims(NOW, "bob", org, BOTH)), null, null);

    JsonNode forAdmin = api.get(VERSION, path(VERSION, digest), admin(org)).json();
    assertThat(forAdmin.path("addedBy").asString()).isEqualTo("alice");
    assertThat(forAdmin.path("retiredBy").asString()).isEqualTo("bob");
    JsonNode forEvaluator = api.get(VERSION, path(VERSION, digest), evaluator(org)).json();
    assertThat(forEvaluator.has("addedBy")).isFalse();
    assertThat(forEvaluator.has("retiredBy")).isFalse();
    assertThat(forEvaluator.path("retiredAt").asString()).isEqualTo(NOW.toString());
    JsonNode listed =
        api.get(VERSIONS, VERSIONS + "?id=" + q(P + "subs"), evaluator(org))
            .json()
            .path("items")
            .get(0);
    assertThat(listed.has("addedBy")).isFalse();
    assertThat(listed.has("retiredBy")).isFalse();
    JsonNode listedForAdmin =
        api.get(VERSIONS, VERSIONS + "?id=" + q(P + "subs"), admin(org))
            .json()
            .path("items")
            .get(0);
    assertThat(listedForAdmin.path("addedBy").asString()).isEqualTo("alice");
  }

  // --- publishing, reading, retiring --------------------------------------------------------

  @Test
  void ac22ToAc25PublishReadAndConflicts() {
    String org = org();
    String token = admin(org);
    byte[] bytes = TestPolicies.bytes(P + "main", "1");

    ApiHarness.Answer created = api.post(POLICIES, POLICIES, token, "application/json", bytes);
    assertThat(created.status()).isEqualTo(201);
    String digest = TestPolicies.sha256(bytes);
    assertThat(created.header("Location")).isEqualTo("/v1/policies/sha256/" + digest);
    JsonNode version = created.json();
    assertThat(version.path("id").asString()).isEqualTo(P + "main");
    assertThat(version.path("version").asString()).isEqualTo("1");
    assertThat(version.path("digest").path("algorithm").asString()).isEqualTo("sha-256");
    assertThat(version.path("digest").path("value").asString()).isEqualTo(digest);
    assertThat(version.path("size").asLong()).isEqualTo(bytes.length);
    assertThat(version.path("kind").asString()).isEqualTo("published");
    assertThat(version.path("addedBy").asString()).isEqualTo("alice");
    assertThat(version.path("addedAt").asString()).isEqualTo(NOW.toString());
    assertThat(version.path("retired").asBoolean()).isFalse();

    ApiHarness.Answer content = api.get(CONTENT, path(CONTENT, digest), token);
    assertThat(content.bytes()).isEqualTo(bytes);
    assertThat(content.header("Content-Type")).startsWith("application/json");
    assertThat(TestPolicies.sha256(content.bytes())).isEqualTo(digest);
    JsonNode metadata = api.get(VERSION, path(VERSION, digest), token).json();
    assertThat(metadata).isEqualTo(version);

    ApiHarness.Answer again =
        api.post(POLICIES, POLICIES, token, "application/json; charset=utf-8", bytes);
    assertThat(again.status()).isEqualTo(200);
    assertThat(again.json()).isEqualTo(version);
    assertThat(
            api.get(VERSIONS, VERSIONS + "?id=" + q(P + "main"), token).json().path("items").size())
        .isEqualTo(1);

    ApiHarness.Answer conflict =
        api.post(
            POLICIES,
            POLICIES,
            token,
            "application/json",
            TestPolicies.bytes(P + "main", "1", ",\"maxAssessmentAgeSeconds\":3600"));
    assertThat(conflict.status()).isEqualTo(409);
    assertThat(conflict.code()).isEqualTo("VERSION_CONFLICT");
    assertThat(conflict.json().path("storedDigest").path("value").asString()).isEqualTo(digest);

    api.post(RETIRE, path(RETIRE, digest), token, null, null);
    ApiHarness.Answer retired = api.post(POLICIES, POLICIES, token, "application/json", bytes);
    assertThat(retired.status()).isEqualTo(409);
    assertThat(retired.code()).isEqualTo("POLICY_VERSION_RETIRED");
  }

  @Test
  void ac26InvalidPoliciesListEveryViolationWithoutContent() {
    String token = admin(org());
    ApiHarness.Answer syntax =
        api.post(
            POLICIES,
            POLICIES,
            token,
            "application/json",
            "{\n  \"a\": secretvalue}".getBytes(StandardCharsets.UTF_8));
    assertThat(syntax.status()).isEqualTo(422);
    assertThat(syntax.code()).isEqualTo("POLICY_INVALID");
    JsonNode violation = syntax.json().path("violations").get(0);
    assertThat(violation.path("code").asString()).isEqualTo("JSON_SYNTAX");
    assertThat(violation.path("position").path("line").asInt()).isEqualTo(2);
    assertThat(violation.path("position").path("column").asInt()).isEqualTo(8);
    assertThat(violation.path("position").path("byteOffset").asLong()).isEqualTo(9);
    assertThat(new String(syntax.bytes(), StandardCharsets.UTF_8)).doesNotContain("secretvalue");

    byte[] profile =
        "{\"specVersion\":\"0.3-draft\",\"type\":\"FitnessProfile\",\"secret\":\"hidden-value\"}"
            .getBytes(StandardCharsets.UTF_8);
    ApiHarness.Answer other = api.post(POLICIES, POLICIES, token, "application/json", profile);
    assertThat(other.status()).isEqualTo(422);
    assertThat(other.json().path("violations").size()).isGreaterThan(1);
    assertThat(new String(other.bytes(), StandardCharsets.UTF_8))
        .doesNotContain("hidden-value")
        .doesNotContain("FitnessProfile");
  }

  @Test
  void ac27And28SizeAndContentTypeAreCheckedBeforeStoring() {
    String org = org();
    String token = admin(org);
    byte[] tooLarge = new byte[16 * 1024 * 1024 + 1];
    Arrays.fill(tooLarge, (byte) ' ');

    ApiHarness.Answer withLength =
        api.post(POLICIES, POLICIES, token, "application/json", tooLarge);
    assertThat(withLength.status()).isEqualTo(413);
    assertThat(withLength.code()).isEqualTo("POLICY_TOO_LARGE");
    ApiHarness.Answer chunked = api.postChunked(POLICIES, POLICIES, token, tooLarge);
    assertThat(chunked.status()).isEqualTo(413);
    assertThat(chunked.code()).isEqualTo("POLICY_TOO_LARGE");

    byte[] valid = TestPolicies.bytes(P + "types", "1");
    for (String type : List.of("text/plain", "application/jsonx", "application/xml")) {
      ApiHarness.Answer answer = api.post(POLICIES, POLICIES, token, type, valid);
      assertThat(answer.status()).as(type).isEqualTo(415);
      assertThat(answer.code()).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
    }
    assertThat(api.post(POLICIES, POLICIES, token, null, valid).status()).isEqualTo(415);
    assertThat(api.get(POLICIES, POLICIES, token).json().path("items").size()).isZero();

    assertThat(api.postChunked(POLICIES, POLICIES, token, valid).status()).isEqualTo(201);
    assertThat(
            api.post(POLICIES, POLICIES, token, "Application/JSON; charset=UTF-8", valid).status())
        .isEqualTo(200);
  }

  @Test
  void ac19ToAc21DigestsMustBeWellFormed() {
    String token = admin(org());
    String upper = TestPolicies.sha256("x").toUpperCase(java.util.Locale.ROOT);
    for (String hex : List.of(upper, "abc", TestPolicies.sha256("x") + "0", "g".repeat(64))) {
      for (ApiHarness.Answer answer :
          List.of(
              api.get(VERSION, path(VERSION, hex), token),
              api.get(CONTENT, path(CONTENT, hex), token),
              api.post(RETIRE, path(RETIRE, hex), token, null, null),
              api.get(DIFF, path(DIFF, hex) + "?to=" + TestPolicies.sha256("x"), token))) {
        assertThat(answer.status()).as(hex).isEqualTo(400);
        assertThat(answer.code()).isEqualTo("INVALID_DIGEST");
        assertThat(answer.json().path("parameter").asString()).isEqualTo("hex");
      }
    }
    String unknown = TestPolicies.sha256("unknown");
    assertThat(api.get(VERSION, path(VERSION, unknown), token).code())
        .isEqualTo("POLICY_NOT_FOUND");
    assertThat(api.get(CONTENT, path(CONTENT, unknown), token).status()).isEqualTo(404);
  }

  @Test
  void ac29And30RetiringIsIdempotent() {
    String org = org();
    String token = admin(org);
    String one = publish(token, TestPolicies.bytes(P + "r", "1"));
    String two = publish(token, TestPolicies.bytes(P + "r", "2"));

    ApiHarness.Answer first = api.post(RETIRE, path(RETIRE, two), token, null, null);
    assertThat(first.status()).isEqualTo(200);
    assertThat(first.json().path("alreadyRetired").asBoolean()).isFalse();
    assertThat(first.json().path("retired").asBoolean()).isTrue();
    assertThat(first.json().path("retiredBy").asString()).isEqualTo("alice");
    assertThat(first.json().path("retiredAt").asString()).isEqualTo(NOW.toString());

    JsonNode entry = api.get(POLICIES, POLICIES, token).json().path("items").get(0);
    assertThat(entry.path("newest").path("digest").path("value").asString()).isEqualTo(one);

    clock.advance(Duration.ofMinutes(1));
    try {
      ApiHarness.Answer second =
          api.post(
              RETIRE, path(RETIRE, two), gateway.es256(claims(NOW, "bob", org, BOTH)), null, null);
      assertThat(second.status()).isEqualTo(200);
      assertThat(second.json().path("alreadyRetired").asBoolean()).isTrue();
      assertThat(second.json().path("retiredBy").asString()).isEqualTo("alice");
      assertThat(second.json().path("retiredAt").asString()).isEqualTo(NOW.toString());
    } finally {
      clock.set(NOW);
    }
    assertThat(
            api.post(RETIRE, path(RETIRE, TestPolicies.sha256("none")), token, null, null).code())
        .isEqualTo("POLICY_NOT_FOUND");
  }

  // --- lists ---------------------------------------------------------------------------------

  @Test
  void ac15AndEc6OnePolicyPerIdInByteOrder() {
    String org = org();
    String token = admin(org);
    publish(token, TestPolicies.bytes(P + "b", "1"));
    String b2 = publish(token, TestPolicies.bytes(P + "b", "2"));
    publish(token, TestPolicies.bytes(P + "a", "1"));
    String upper = publish(token, TestPolicies.bytes(P + "Z", "1"));
    api.post(RETIRE, path(RETIRE, upper), token, null, null);

    JsonNode items = api.get(POLICIES, POLICIES, evaluator(org)).json().path("items");
    assertThat(items.size()).isEqualTo(3);
    assertThat(items.get(0).path("id").asString()).isEqualTo(P + "Z");
    assertThat(items.get(0).has("newest")).isFalse();
    assertThat(items.get(0).path("versionCount").asInt()).isEqualTo(1);
    assertThat(items.get(1).path("id").asString()).isEqualTo(P + "a");
    assertThat(items.get(2).path("id").asString()).isEqualTo(P + "b");
    assertThat(items.get(2).path("newest").path("version").asString()).isEqualTo("2");
    assertThat(items.get(2).path("newest").path("digest").path("value").asString()).isEqualTo(b2);
    assertThat(items.get(2).path("versionCount").asInt()).isEqualTo(2);
  }

  @Test
  void ac16AndEc8VersionsNewestFirstAndExactIds() {
    String org = org();
    String token = admin(org);
    String odd = P + "x#y?z&w=1";
    for (String version : List.of("10", "9", "11")) {
      publish(token, TestPolicies.bytes(odd, version));
    }
    publish(token, TestPolicies.bytes(P + "x", "1"));

    JsonNode items = api.get(VERSIONS, VERSIONS + "?id=" + q(odd), token).json().path("items");
    assertThat(items.size()).isEqualTo(3);
    assertThat(items.get(0).path("version").asString()).isEqualTo("11");
    assertThat(items.get(1).path("version").asString()).isEqualTo("9");
    assertThat(items.get(2).path("version").asString()).isEqualTo("10");
    assertThat(items.get(0).path("kind").asString()).isEqualTo("published");

    JsonNode one = api.get(VERSIONS, VERSIONS + "?id=" + q(odd) + "&version=9", token).json();
    assertThat(one.path("items").size()).isEqualTo(1);
    assertThat(one.has("next")).isFalse();
    assertThat(
            api.get(VERSIONS, VERSIONS + "?id=" + q(odd) + "&version=12", token)
                .json()
                .path("items")
                .size())
        .isZero();
    assertThat(
            api.get(VERSIONS, VERSIONS + "?id=" + q(P + "unknown"), token)
                .json()
                .path("items")
                .size())
        .isZero();
  }

  @Test
  void ac17PagesReturnEveryItemOnceWhilePublishingAndRetiring() {
    String org = org();
    String token = admin(org);
    List<String> digests = new ArrayList<>();
    for (int i = 1; i <= 5; i++) {
      digests.add(publish(token, TestPolicies.bytes(P + "paged", Integer.toString(i))));
      publish(token, TestPolicies.bytes(P + "p" + i, "1"));
    }

    List<String> versions = new ArrayList<>();
    String base = VERSIONS + "?id=" + q(P + "paged") + "&limit=2";
    JsonNode page = api.get(VERSIONS, base, token).json();
    page.path("items").forEach(v -> versions.add(v.path("version").asString()));
    publish(token, TestPolicies.bytes(P + "paged", "6"));
    api.post(RETIRE, path(RETIRE, digests.get(1)), token, null, null);
    while (page.has("next")) {
      page = api.get(VERSIONS, base + "&cursor=" + page.path("next").asString(), token).json();
      page.path("items").forEach(v -> versions.add(v.path("version").asString()));
    }
    assertThat(versions).containsExactly("5", "4", "3", "2", "1");

    List<String> ids = new ArrayList<>();
    JsonNode policies = api.get(POLICIES, POLICIES + "?limit=4", token).json();
    policies.path("items").forEach(p -> ids.add(p.path("id").asString()));
    publish(token, TestPolicies.bytes(P + "a-new", "1"));
    while (policies.has("next")) {
      policies =
          api.get(POLICIES, POLICIES + "?limit=4&cursor=" + policies.path("next").asString(), token)
              .json();
      policies.path("items").forEach(p -> ids.add(p.path("id").asString()));
    }
    assertThat(ids).containsExactly(P + "p1", P + "p2", P + "p3", P + "p4", P + "p5", P + "paged");
    assertThat(api.get(POLICIES, POLICIES, token).json().has("next")).isFalse();
  }

  @Test
  void ac18BadLimitsCursorsAndMissingIdsAre400() {
    String token = admin(org());
    for (String limit : List.of("0", "1001", "-1", "abc", "", "10000", "1.5")) {
      ApiHarness.Answer answer = api.get(POLICIES, POLICIES + "?limit=" + q(limit), token);
      assertThat(answer.status()).as(limit).isEqualTo(400);
      assertThat(answer.code()).isEqualTo("INVALID_LIMIT");
    }
    assertThat(api.get(POLICIES, POLICIES + "?limit=1000", token).status()).isEqualTo(200);
    assertThat(api.get(POLICIES, POLICIES + "?limit=1", token).status()).isEqualTo(200);
    assertThat(api.get(VERSIONS, VERSIONS + "?id=x&limit=0", token).code())
        .isEqualTo("INVALID_LIMIT");

    ApiHarness.Answer missing = api.get(VERSIONS, VERSIONS, token);
    assertThat(missing.status()).isEqualTo(400);
    assertThat(missing.code()).isEqualTo("MISSING_PARAMETER");
    assertThat(missing.json().path("parameter").asString()).isEqualTo("id");

    String org = org();
    String admin = admin(org);
    for (int i = 1; i <= 3; i++) {
      publish(admin, TestPolicies.bytes(P + "c", Integer.toString(i)));
      publish(admin, TestPolicies.bytes(P + "c" + i, "1"));
    }
    String versionsCursor =
        api.get(VERSIONS, VERSIONS + "?id=" + q(P + "c") + "&limit=1", admin)
            .json()
            .path("next")
            .asString();
    String policiesCursor =
        api.get(POLICIES, POLICIES + "?limit=1", admin).json().path("next").asString();
    Base64.Encoder b64 = Base64.getUrlEncoder().withoutPadding();
    for (String bad :
        List.of(
            "%%%",
            "abc",
            b64.encodeToString("[]".getBytes(StandardCharsets.UTF_8)),
            b64.encodeToString(
                "{\"l\":\"versions\",\"q\":1,\"k\":\"5\"}".getBytes(StandardCharsets.UTF_8)),
            versionsCursor)) {
      ApiHarness.Answer answer = api.get(POLICIES, POLICIES + "?cursor=" + q(bad), admin);
      assertThat(answer.status()).as(bad).isEqualTo(400);
      assertThat(answer.code()).isEqualTo("INVALID_CURSOR");
    }
    for (String bad : List.of(policiesCursor, "x".repeat(5000))) {
      assertThat(
              api.get(VERSIONS, VERSIONS + "?id=" + q(P + "c") + "&cursor=" + q(bad), admin).code())
          .isEqualTo("INVALID_CURSOR");
    }
    // a cursor of another query (another id, or with a version filter)
    assertThat(
            api.get(VERSIONS, VERSIONS + "?id=" + q(P + "c1") + "&cursor=" + versionsCursor, admin)
                .code())
        .isEqualTo("INVALID_CURSOR");
    assertThat(
            api.get(
                    VERSIONS,
                    VERSIONS + "?id=" + q(P + "c") + "&version=1&cursor=" + versionsCursor,
                    admin)
                .code())
        .isEqualTo("INVALID_CURSOR");
    assertThat(
            api.get(VERSIONS, VERSIONS + "?id=" + q(P + "c") + "&cursor=" + versionsCursor, admin)
                .status())
        .isEqualTo(200);
  }

  // --- diff ------------------------------------------------------------------------------------

  @Test
  void ac31ToAc33AndEc7Diffs() {
    String org = org();
    String token = admin(org);
    byte[] oneBytes = TestPolicies.bytes(P + "d", "1");
    String one = publish(token, oneBytes);
    String two =
        publish(token, TestPolicies.bytes(P + "d", "2", ",\"maxAssessmentAgeSeconds\":3600"));

    JsonNode diff = api.get(DIFF, path(DIFF, one) + "?to=" + two, evaluator(org)).json();
    assertThat(diff.path("samePolicy").asBoolean()).isTrue();
    assertThat(diff.path("digestsEqual").asBoolean()).isFalse();
    assertThat(diff.path("noChangeInContent").asBoolean()).isFalse();
    assertThat(diff.path("from").path("digest").path("value").asString()).isEqualTo(one);
    assertThat(diff.path("to").path("digest").path("value").asString()).isEqualTo(two);
    JsonNode changes = diff.path("changes");
    assertThat(changes.size()).isEqualTo(2);
    JsonNode version = changes.get(0);
    assertThat(version.path("location").asString()).isEqualTo("version");
    assertThat(version.path("oldValue").path("value").asString()).isEqualTo("1");
    assertThat(version.path("newValue").path("value").asString()).isEqualTo("2");
    JsonNode age = changes.get(1);
    assertThat(age.path("kind").asString()).isEqualTo("changed");
    assertThat(age.path("location").asString()).isEqualTo("maxAssessmentAgeSeconds");
    assertThat(age.path("oldValue").path("source").asString()).isEqualTo("not-set");
    assertThat(age.path("oldValue").has("value")).isFalse();
    assertThat(age.path("newValue").path("source").asString()).isEqualTo("stated");
    assertThat(age.path("newValue").path("value").asLong()).isEqualTo(3600);

    // EC-7: a candidate identical to the stored version; nothing is stored
    JsonNode same = api.post(DIFF, path(DIFF, one), token, "application/json", oneBytes).json();
    assertThat(same.path("noChangeInContent").asBoolean()).isTrue();
    assertThat(same.path("digestsEqual").asBoolean()).isTrue();
    byte[] candidate = TestPolicies.bytes(P + "other", "7");
    JsonNode other = api.post(DIFF, path(DIFF, one), token, "application/json", candidate).json();
    assertThat(other.path("samePolicy").asBoolean()).isFalse();
    assertThat(
            api.get(VERSIONS, VERSIONS + "?id=" + q(P + "other"), token)
                .json()
                .path("items")
                .size())
        .isZero();

    assertThat(
            api.post(
                    DIFF,
                    path(DIFF, one),
                    token,
                    "application/json",
                    "{".getBytes(StandardCharsets.UTF_8))
                .code())
        .isEqualTo("POLICY_INVALID");
    assertThat(api.post(DIFF, path(DIFF, one), token, "text/plain", candidate).status())
        .isEqualTo(415);
    byte[] tooLarge = new byte[16 * 1024 * 1024 + 1];
    assertThat(api.postChunked(DIFF, path(DIFF, one), token, tooLarge).code())
        .isEqualTo("POLICY_TOO_LARGE");

    String unknown = TestPolicies.sha256("unknown");
    assertThat(api.get(DIFF, path(DIFF, unknown) + "?to=" + two, token).code())
        .isEqualTo("POLICY_NOT_FOUND");
    assertThat(api.get(DIFF, path(DIFF, one) + "?to=" + unknown, token).code())
        .isEqualTo("POLICY_NOT_FOUND");
    assertThat(api.post(DIFF, path(DIFF, unknown), token, "application/json", candidate).code())
        .isEqualTo("POLICY_NOT_FOUND");
    ApiHarness.Answer noTo = api.get(DIFF, path(DIFF, one), token);
    assertThat(noTo.code()).isEqualTo("MISSING_PARAMETER");
    assertThat(noTo.json().path("parameter").asString()).isEqualTo("to");
    ApiHarness.Answer badTo = api.get(DIFF, path(DIFF, one) + "?to=XYZ", token);
    assertThat(badTo.code()).isEqualTo("INVALID_DIGEST");
    assertThat(badTo.json().path("parameter").asString()).isEqualTo("to");
  }

  @Test
  void ec1ConcurrentPublishersOfTheSameVersionGetOne201AndOne409() throws Exception {
    String org = org();
    String token = admin(org);
    List<Callable<Integer>> calls = new ArrayList<>();
    for (int i = 0; i < 2; i++) {
      byte[] bytes =
          TestPolicies.bytes(P + "race", "5", ",\"maxAssessmentAgeSeconds\":" + (100 + i));
      calls.add(() -> api.post(POLICIES, POLICIES, token, "application/json", bytes).status());
    }
    List<Integer> statuses = new ArrayList<>();
    try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
      for (Future<Integer> f : executor.invokeAll(calls)) {
        statuses.add(f.get());
      }
    }
    assertThat(statuses).containsExactlyInAnyOrder(201, 409);
  }

  // --- unavailable dependencies --------------------------------------------------------------

  @Test
  void ac34AnUnreachableStoreIs503WhileTheCallerStillWorks() throws IOException {
    PGSimpleDataSource unreachable = new PGSimpleDataSource();
    try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
      unreachable.setURL("jdbc:postgresql://127.0.0.1:" + socket.getLocalPort() + "/ova");
    }
    Javalin down = server(gateway, clock, new PolicyStore(unreachable, clock, UUID::randomUUID));
    try {
      ApiHarness downApi = new ApiHarness(down);
      String token = admin(org());
      String hex = TestPolicies.sha256("x");
      assertThat(downApi.get(CALLER, CALLER, token).status()).isEqualTo(200);
      for (ApiHarness.Answer answer :
          List.of(
              downApi.get(POLICIES, POLICIES, token),
              downApi.get(VERSIONS, VERSIONS + "?id=x", token),
              downApi.get(VERSION, path(VERSION, hex), token),
              downApi.get(CONTENT, path(CONTENT, hex), token),
              downApi.post(
                  POLICIES, POLICIES, token, "application/json", TestPolicies.bytes(P + "x", "1")),
              downApi.post(RETIRE, path(RETIRE, hex), token, null, null),
              downApi.get(DIFF, path(DIFF, hex) + "?to=" + hex, token))) {
        assertThat(answer.status()).isEqualTo(503);
        assertThat(answer.code()).isEqualTo("STORE_UNAVAILABLE");
        assertThat(answer.header("Retry-After")).isEqualTo("5");
      }
    } finally {
      down.stop();
    }
  }

  @Test
  void ac2WithoutAGatewayEverySignedInEndpointIs503() {
    Javalin closed = OvaServer.create(0, () -> true, OpenApiDocument.loadAsJson()).start();
    try {
      ApiHarness closedApi = new ApiHarness(closed);
      String hex = TestPolicies.sha256("x");
      String token = admin(org());
      for (ApiHarness.Answer answer :
          List.of(
              closedApi.get(CALLER, CALLER, token),
              closedApi.get(POLICIES, POLICIES, null),
              closedApi.get(VERSIONS, VERSIONS + "?id=x", token),
              closedApi.get(VERSION, path(VERSION, hex), token),
              closedApi.get(CONTENT, path(CONTENT, hex), token),
              closedApi.post(POLICIES, POLICIES, token, "application/json", new byte[] {'{', '}'}),
              closedApi.post(RETIRE, path(RETIRE, hex), token, null, null),
              closedApi.get(DIFF, path(DIFF, hex) + "?to=" + hex, token),
              closedApi.post(
                  DIFF, path(DIFF, hex), token, "application/json", new byte[] {'{', '}'}))) {
        assertThat(answer.status()).isEqualTo(503);
        assertThat(answer.code()).isEqualTo("GATEWAY_NOT_CONFIGURED");
      }
      assertThat(closedApi.get("/livez", "/livez", null).status()).isEqualTo(200);
      assertThat(closedApi.get("/readyz", "/readyz", null).status()).isEqualTo(200);
      assertThat(closedApi.get("/openapi.json", "/openapi.json", null).status()).isEqualTo(200);
    } finally {
      closed.stop();
    }
  }

  @Test
  void ac8AndEc2WithoutACurrentJwksSignedInCallsAre503() {
    try (TestGateway broken = new TestGateway()) {
      broken.answerWith(500);
      MutableClock own = new MutableClock(NOW);
      Javalin server =
          server(
              broken, own, new PolicyStore(postgres.getPostgresDatabase(), own, UUID::randomUUID));
      try {
        ApiHarness brokenApi = new ApiHarness(server);
        String token = broken.es256(claims(NOW, "alice", org(), BOTH));
        ApiHarness.Answer answer = brokenApi.get(CALLER, CALLER, token);
        assertThat(answer.status()).isEqualTo(503);
        assertThat(answer.code()).isEqualTo("GATEWAY_JWKS_UNAVAILABLE");
        assertThat(answer.header("Retry-After")).isEqualTo("30");
        // a malformed token is still a 401
        assertThat(brokenApi.get(CALLER, CALLER, "garbage").status()).isEqualTo(401);
        assertThat(brokenApi.get("/livez", "/livez", null).status()).isEqualTo(200);

        broken.answerWith(200);
        own.advance(Duration.ofSeconds(30));
        assertThat(brokenApi.get(CALLER, CALLER, token).status()).isEqualTo(200);

        // the copy grows older than the maximum age while fetches fail: 503, not 401
        broken.answerWith(500);
        own.advance(Duration.ofMinutes(61));
        Map<String, Object> fresh = claims(own.instant(), "alice", org(), BOTH);
        ApiHarness.Answer stale =
            brokenApi.post(
                POLICIES,
                POLICIES,
                broken.es256(fresh),
                "application/json",
                TestPolicies.bytes(P + "stale", "1"));
        assertThat(stale.status()).isEqualTo(503);
        assertThat(stale.code()).isEqualTo("GATEWAY_JWKS_UNAVAILABLE");
      } finally {
        server.stop();
      }
    }
  }

  @Test
  void ec3AKeyRotationIsPickedUpByOneExtraFetch() throws Exception {
    try (TestGateway rotating = new TestGateway()) {
      MutableClock own = new MutableClock(NOW);
      Javalin server =
          server(
              rotating,
              own,
              new PolicyStore(postgres.getPostgresDatabase(), own, UUID::randomUUID));
      try {
        ApiHarness rotatingApi = new ApiHarness(server);
        String org = org();
        String oldToken = rotating.es256(claims(NOW, "alice", org, BOTH));
        assertThat(rotatingApi.get(CALLER, CALLER, oldToken).status()).isEqualTo(200);
        int fetches = rotating.fetches();

        com.nimbusds.jose.jwk.ECKey next =
            new com.nimbusds.jose.jwk.gen.ECKeyGenerator(com.nimbusds.jose.jwk.Curve.P_256)
                .keyID("ec-2")
                .generate();
        rotating.publish(List.of(next));
        own.advance(Duration.ofSeconds(31));
        String newToken =
            TestGateway.sign(
                new JWSHeader.Builder(JWSAlgorithm.ES256).keyID("ec-2").build(),
                claims(own.instant(), "alice", org, BOTH),
                next);
        assertThat(rotatingApi.get(CALLER, CALLER, newToken).status()).isEqualTo(200);
        assertThat(rotating.fetches()).isEqualTo(fetches + 1);
        assertThat(rotatingApi.get(CALLER, CALLER, oldToken).status()).isEqualTo(401);
        assertThat(rotating.fetches()).isEqualTo(fetches + 1);
      } finally {
        server.stop();
      }
    }
  }
}
