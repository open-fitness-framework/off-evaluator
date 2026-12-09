package org.openfitnessframework.off.evaluator.server.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.openfitnessframework.off.evaluator.server.TestGateway.claims;

import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import io.javalin.Javalin;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.evaluator.db.DatabaseMigrator;
import org.openfitnessframework.off.evaluator.definition.DefinitionFolder;
import org.openfitnessframework.off.evaluator.definition.SupportedSet;
import org.openfitnessframework.off.evaluator.fetch.FetchLocation;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;
import org.openfitnessframework.off.evaluator.fetch.Fetcher;
import org.openfitnessframework.off.evaluator.fetch.HostResolver;
import org.openfitnessframework.off.evaluator.policy.PolicyDrafts;
import org.openfitnessframework.off.evaluator.policy.PolicyStore;
import org.openfitnessframework.off.evaluator.server.MutableClock;
import org.openfitnessframework.off.evaluator.server.TestDatabase;
import org.openfitnessframework.off.evaluator.server.TestGateway;
import org.openfitnessframework.off.evaluator.server.config.FetchConfiguration;
import org.openfitnessframework.off.evaluator.server.gateway.GatewayKeys;
import org.openfitnessframework.off.evaluator.server.gateway.GatewaySettings;
import org.openfitnessframework.off.evaluator.server.gateway.TokenVerifier;
import org.postgresql.ds.PGSimpleDataSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code POST /v1/policies/drafts} (PROJ-8) end to end in the server: sign-in, body limits, the
 * store, the fetcher with {@code OVA_FETCH_CA_FILE}, and every answer validated against {@code
 * openapi.yaml}. Issuer keys, the CA and the TLS certificate are generated at test time.
 */
class DraftApiTest {

  private static final Instant NOW = Instant.parse("2026-12-09T10:00:00Z");
  private static final String DRAFTS = "/v1/policies/drafts";
  private static final String POLICIES = "/v1/policies";
  private static final String DIFF = "/v1/policies/sha256/{hex}/diff";
  private static final String RETIRE = "/v1/policies/sha256/{hex}/retire";
  private static final String ISSUER_HOST = "issuer.test";
  private static final String P = "https://org.example/policies/drafts";

  @TempDir static Path dir;

  private static EmbeddedPostgres postgres;
  private static TestGateway gateway;
  private static MutableClock clock;
  private static Stub keys;
  private static Stub ofc;
  private static Stub tls;
  private static FetchRules rules;
  private static SupportedSet definitions;
  private static Javalin app;
  private static ApiHarness api;
  private static String definition;

  @BeforeAll
  static void start() throws Exception {
    postgres = EmbeddedPostgres.start();
    new DatabaseMigrator().migrate(TestDatabase.settings(postgres));
    gateway = new TestGateway();
    clock = new MutableClock(NOW);
    keys =
        new Stub(HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 50));
    ofc =
        new Stub(HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 50));
    Path caFile = dir.resolve("ca.pem");
    tls = new Stub(httpsServer(caFile));
    rules =
        FetchConfiguration.fromEnvironment(
            Map.of(
                FetchConfiguration.ALLOWED_HOSTS,
                "127.0.0.1," + ISSUER_HOST,
                FetchConfiguration.CA_FILE,
                caFile.toString()));
    definitions =
        DefinitionFolder.read(
            Path.of(
                Objects.requireNonNull(
                        DraftApiTest.class.getResource("/spec-examples/appendix-a/definitions"))
                    .toURI()));
    var ref = definitions.listed().getFirst().ref();
    definition =
        "{\"id\":\""
            + ref.id()
            + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
            + ref.digest().value()
            + "\"}}";
    app = server(new PolicyStore(postgres.getPostgresDatabase(), clock, UUID::randomUUID));
    api = new ApiHarness(app);
  }

  @AfterAll
  static void stop() throws IOException {
    app.stop();
    gateway.close();
    keys.close();
    ofc.close();
    tls.close();
    postgres.close();
  }

  private static Javalin server(PolicyStore store) {
    GatewaySettings settings = SignedInApiTest.settings(gateway);
    GatewayKeys gatewayKeys =
        new GatewayKeys(
            settings.jwksUrl(),
            settings.jwksMaxAge(),
            new Fetcher(FetchRules.of(List.of("127.0.0.1"), List.of())),
            clock);
    HostResolver resolver =
        host ->
            host.equals(ISSUER_HOST)
                ? List.of(InetAddress.getLoopbackAddress())
                : HostResolver.SYSTEM.resolve(host);
    PolicyDrafts drafts =
        new PolicyDrafts(
            PolicyDrafts.Store.of(store),
            rules,
            resolver,
            FetchLocation.base("http://127.0.0.1:" + ofc.port() + "/ofc/", rules),
            definitions);
    return OvaServer.create(
            0,
            () -> true,
            OpenApiDocument.loadAsJson(),
            new SignedInApi(
                new TokenVerifier(settings, gatewayKeys, clock),
                store,
                ProblemCatalogue.load(),
                null,
                new DraftApi(drafts)))
        .start();
  }

  /** An HTTPS server whose CA and certificate are made with keytool; the CA goes to caFile. */
  private static HttpsServer httpsServer(Path caFile) throws Exception {
    String password = UUID.randomUUID().toString();
    Path ca = dir.resolve("ca.p12");
    Path server = dir.resolve("server.p12");
    Path request = dir.resolve("server.csr");
    Path certificate = dir.resolve("server.pem");
    keytool(
        "-genkeypair",
        "-alias",
        "ca",
        "-keyalg",
        "EC",
        "-groupname",
        "secp256r1",
        "-dname",
        "CN=draft test CA",
        "-ext",
        "bc:c",
        "-validity",
        "2",
        "-storetype",
        "PKCS12",
        "-keystore",
        ca.toString(),
        "-storepass",
        password);
    keytool(
        "-exportcert",
        "-rfc",
        "-alias",
        "ca",
        "-keystore",
        ca.toString(),
        "-storepass",
        password,
        "-file",
        caFile.toString());
    keytool(
        "-genkeypair",
        "-alias",
        "server",
        "-keyalg",
        "EC",
        "-groupname",
        "secp256r1",
        "-dname",
        "CN=" + ISSUER_HOST,
        "-validity",
        "2",
        "-storetype",
        "PKCS12",
        "-keystore",
        server.toString(),
        "-storepass",
        password);
    keytool(
        "-certreq",
        "-alias",
        "server",
        "-keystore",
        server.toString(),
        "-storepass",
        password,
        "-file",
        request.toString());
    keytool(
        "-gencert",
        "-rfc",
        "-alias",
        "ca",
        "-keystore",
        ca.toString(),
        "-storepass",
        password,
        "-infile",
        request.toString(),
        "-outfile",
        certificate.toString(),
        "-ext",
        "SAN=dns:" + ISSUER_HOST,
        "-validity",
        "2");
    keytool(
        "-importcert",
        "-noprompt",
        "-alias",
        "ca",
        "-file",
        caFile.toString(),
        "-keystore",
        server.toString(),
        "-storepass",
        password);
    keytool(
        "-importcert",
        "-alias",
        "server",
        "-file",
        certificate.toString(),
        "-keystore",
        server.toString(),
        "-storepass",
        password);
    KeyStore store = KeyStore.getInstance("PKCS12");
    try (InputStream in = Files.newInputStream(server)) {
      store.load(in, password.toCharArray());
    }
    KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    kmf.init(store, password.toCharArray());
    SSLContext context = SSLContext.getInstance("TLS");
    context.init(kmf.getKeyManagers(), null, null);
    HttpsServer https =
        HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 50);
    https.setHttpsConfigurator(new HttpsConfigurator(context));
    return https;
  }

  private static void keytool(String... args) throws IOException, InterruptedException {
    List<String> command = new ArrayList<>();
    command.add(Path.of(System.getProperty("java.home"), "bin", "keytool").toString());
    command.addAll(List.of(args));
    Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertThat(process.waitFor()).as(output).isZero();
  }

  /** Serves JSON bodies per request target; {@code 404} for anything else. */
  static final class Stub implements AutoCloseable {
    private final HttpServer server;
    private final Map<String, String> bodies = new ConcurrentHashMap<>();
    final List<String> requests = new CopyOnWriteArrayList<>();

    Stub(HttpServer server) {
      this.server = server;
      server.createContext(
          "/",
          exchange -> {
            try (exchange) {
              String target = exchange.getRequestURI().getRawPath();
              String query = exchange.getRequestURI().getRawQuery();
              if (query != null) {
                target += "?" + query;
              }
              requests.add(target);
              String body = bodies.get(target);
              if (body == null) {
                exchange.sendResponseHeaders(404, -1);
                return;
              }
              byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
              exchange.getResponseHeaders().add("Content-Type", "application/json");
              exchange.sendResponseHeaders(200, bytes.length);
              exchange.getResponseBody().write(bytes);
            }
          });
      server.start();
    }

    int port() {
      return server.getAddress().getPort();
    }

    void serve(String target, String body) {
      bodies.put(target, body);
    }

    @Override
    public void close() {
      server.stop(0);
    }
  }

  // --- helpers ---------------------------------------------------------------------------------

  private static String org() {
    return "org-" + UUID.randomUUID();
  }

  private static String admin(String org) {
    return gateway.es256(claims(NOW, "alice", org, List.of("ova:policy-admin")));
  }

  private static ECKey ec(String kid) throws Exception {
    return new ECKeyGenerator(Curve.P_256).keyID(kid).generate();
  }

  private static String jwks(JWK... keys) {
    List<String> members = new ArrayList<>();
    for (JWK key : keys) {
      members.add(key.toPublicJWK().toJSONString());
    }
    return "{\"keys\":[" + String.join(",", members) + "]}";
  }

  private static String keysUrl(String path) {
    return "http://127.0.0.1:" + keys.port() + path;
  }

  private static String jwksIssuer(String issuer, String url) {
    return "{\"issuer\":\""
        + issuer
        + "\",\"keys\":{\"from\":\"jwks\",\"url\":\""
        + url
        + "\"},\"allowedDefinitions\":["
        + definition
        + "]}";
  }

  private static String issuerFrom(String issuer, String from) {
    return "{\"issuer\":\""
        + issuer
        + "\",\"keys\":{\"from\":\""
        + from
        + "\"},\"allowedDefinitions\":["
        + definition
        + "]}";
  }

  private static byte[] body(String head, String... issuers) {
    return ("{" + head + ",\"trustedIssuers\":[" + String.join(",", issuers) + "]}")
        .getBytes(StandardCharsets.UTF_8);
  }

  private static ApiHarness.Answer draft(String token, byte[] body) {
    return api.post(DRAFTS, DRAFTS, token, "application/json", body);
  }

  private static JsonNode ok(ApiHarness.Answer answer) {
    assertThat(answer.status())
        .as(new String(answer.bytes(), StandardCharsets.UTF_8))
        .isEqualTo(200);
    return answer.json();
  }

  private static byte[] policyBytes(JsonNode answer) {
    return ApiHarness.JSON.writeValueAsBytes(answer.path("policy"));
  }

  private static String publish(String token, byte[] policy) {
    ApiHarness.Answer answer = api.post(POLICIES, POLICIES, token, "application/json", policy);
    assertThat(answer.status())
        .as(new String(answer.bytes(), StandardCharsets.UTF_8))
        .isEqualTo(201);
    return answer.json().path("digest").path("value").asString();
  }

  // --- tests -----------------------------------------------------------------------------------

  @Test
  void draftsFromAJwksStoresNothingAndPublishesUnchanged() throws Exception {
    String org = org();
    String token = admin(org);
    ECKey key = ec("https://a.example/keys#1");
    RSAKey rsa = new RSAKeyGenerator(2048).keyID("https://a.example/keys#rsa").generate();
    keys.serve("/a.json", jwks(rsa, key));

    JsonNode answer =
        ok(
            draft(
                token,
                body(
                    "\"id\":\"" + P + "\",\"version\":\"1\"",
                    jwksIssuer("https://a.example/issuer", keysUrl("/a.json")))));

    assertThat(answer.propertyNames()).containsExactlyInAnyOrder("policy", "notes", "diff");
    assertThat(answer.path("diff").isNull()).isTrue();
    assertThat(answer.path("notes").size()).isEqualTo(1);
    assertThat(answer.path("notes").get(0).path("code").asString()).isEqualTo("KEY_NOT_P256");
    assertThat(answer.path("notes").get(0).path("kid").asString())
        .isEqualTo("https://a.example/keys#rsa");
    JsonNode policyKey = answer.path("policy").path("trustedIssuers").get(0).path("keys").get(0);
    assertThat(policyKey.path("id").asString()).isEqualTo("https://a.example/keys#1");
    assertThat(policyKey.path("key").path("x").asString()).isEqualTo(key.getX().toString());
    ApiHarness.Answer list = api.get(POLICIES, POLICIES, token);
    assertThat(list.json().path("items").size()).as("AC-2: nothing stored").isZero();

    String digest = publish(token, policyBytes(answer));
    assertThat(digest).hasSize(64);

    JsonNode again =
        ok(
            draft(
                token,
                body(
                    "\"id\":\"" + P + "\",\"version\":\"1\"",
                    jwksIssuer("https://a.example/issuer", keysUrl("/a.json")))));
    assertThat(again.path("notes").get(1).path("code").asString()).isEqualTo("VERSION_IN_USE");
    assertThat(again.path("notes").get(1).has("issuer")).isFalse();
  }

  @Test
  void aDraftWithARetiredBaseKeepsRemovesAndShowsTheDiff() throws Exception {
    String org = org();
    String token = admin(org);
    keys.serve("/b1.json", jwks(ec("https://b.example/keys#1")));
    keys.serve("/b2.json", jwks(ec("https://c.example/keys#1")));
    String base =
        publish(
            token,
            policyBytes(
                ok(
                    draft(
                        token,
                        body(
                            "\"id\":\"" + P + "\",\"version\":\"1\",\"evidenceAccess\":\"summary\"",
                            jwksIssuer("https://b.example/issuer", keysUrl("/b1.json")),
                            jwksIssuer("https://c.example/issuer", keysUrl("/b2.json")))))));
    assertThat(api.post(RETIRE, RETIRE.replace("{hex}", base), token, null, null).status())
        .isEqualTo(200);

    JsonNode answer =
        ok(
            draft(
                token,
                body(
                    "\"version\":\"2\",\"base\":\"" + base + "\"",
                    issuerFrom("https://b.example/issuer", "base"))));

    JsonNode policy = answer.path("policy");
    assertThat(policy.path("id").asString()).isEqualTo(P);
    assertThat(policy.path("evidenceAccess").asString()).isEqualTo("summary");
    assertThat(policy.path("trustedIssuers").size()).isEqualTo(1);
    ApiHarness.Answer stored =
        api.post(DIFF, DIFF.replace("{hex}", base), token, "application/json", policyBytes(answer));
    assertThat(answer.path("diff"))
        .as("AC-15: the same diff as POST /v1/policies/sha256/{hex}/diff")
        .isEqualTo(stored.json());
  }

  @Test
  void aListedOfcIssuerIsFetchedOverTlsWithTheConfiguredCa() throws Exception {
    String token = admin(org());
    String issuer = "https://" + ISSUER_HOST + ":" + tls.port() + "/issuers/a#main";
    String truncated = "https://" + ISSUER_HOST + ":" + tls.port() + "/issuers/b";
    tls.serve("/issuers/a", jwks(ec("https://o.example/1"), ec("https://o.example/2")));
    tls.serve("/issuers/b", jwks(ec("https://o.example/3")));
    ofc.serve(
        "/ofc/v1/issuers?issuer=" + encode(issuer),
        "{\"items\":[{\"issuer\":\""
            + issuer
            + "\",\"jwksUrl\":\"https://elsewhere.example/\",\"kids\":[{\"kid\":"
            + "\"https://o.example/1\"}],\"kidsTruncated\":false}]}");
    ofc.serve(
        "/ofc/v1/issuers?issuer=" + encode(truncated),
        "{\"items\":[{\"issuer\":\"" + truncated + "\",\"kids\":[],\"kidsTruncated\":true}]}");

    JsonNode answer =
        ok(
            draft(
                token,
                body(
                    "\"id\":\"" + P + "\",\"version\":\"1\"",
                    issuerFrom(issuer, "ofc"),
                    issuerFrom(truncated, "ofc"))));

    assertThat(answer.path("notes").size()).isEqualTo(1);
    assertThat(answer.path("notes").get(0).path("code").asString())
        .isEqualTo("KEY_NOT_SEEN_IN_OFC");
    assertThat(answer.path("notes").get(0).path("kid").asString()).isEqualTo("https://o.example/2");
    assertThat(answer.path("policy").path("trustedIssuers").get(0).path("issuer").asString())
        .isEqualTo(issuer);
    assertThat(tls.requests).contains("/issuers/a", "/issuers/b");
  }

  @Test
  void failsWithEveryIssueAndRefusesWhatTheSpecRefuses() throws Exception {
    String org = org();
    String token = admin(org);
    keys.serve("/private.json", "{\"keys\":[{\"kty\":\"oct\",\"k\":\"c2VjcmV0LXRlc3Q\"}]}");

    ApiHarness.Answer failed =
        draft(
            token,
            body(
                "\"id\":\"" + P + "\",\"version\":\"1\"",
                jwksIssuer("https://u.example/", "http://127.0.0.1:1/jwks.json"),
                jwksIssuer("https://p.example/", keysUrl("/private.json")),
                issuerFrom("https://n.example/", "ofc")));
    assertThat(failed.status()).isEqualTo(422);
    assertThat(failed.code()).isEqualTo("DRAFT_FAILED");
    assertThat(failed.json().path("issues").size()).isEqualTo(3);
    assertThat(failed.json().path("issues").get(0).path("cause").asString())
        .isEqualTo("connection");
    assertThat(failed.json().path("issues").get(1).path("code").asString())
        .isEqualTo("JWKS_PRIVATE_KEY");
    assertThat(failed.json().path("issues").get(2).path("cause").asString()).isEqualTo("status");
    assertThat(failed.json().path("issues").get(2).path("status").asInt()).isEqualTo(404);

    keys.serve("/one.json", jwks(ec("https://one.example/1")));
    ApiHarness.Answer invalidPolicy =
        draft(
            token,
            body(
                "\"id\":\"" + P + "\",\"version\":\"1\"",
                "{\"issuer\":\"https://one.example/\",\"keys\":{\"from\":\"jwks\",\"url\":\""
                    + keysUrl("/one.json")
                    + "\"},\"allowedDefinitions\":["
                    + definition
                    + ","
                    + definition
                    + "]}"));
    assertThat(invalidPolicy.status()).isEqualTo(422);
    assertThat(invalidPolicy.code()).isEqualTo("POLICY_INVALID");

    ApiHarness.Answer invalid =
        draft(token, "{\"version\":\"\",\"x\":1}".getBytes(StandardCharsets.UTF_8));
    assertThat(invalid.status()).isEqualTo(400);
    assertThat(invalid.code()).isEqualTo("DRAFT_REQUEST_INVALID");
    assertThat(invalid.json().path("violations").size()).isEqualTo(4);

    String foreign = publish(admin(org()), TestPoliciesForDrafts.policy(P));
    ApiHarness.Answer notFound =
        draft(
            token,
            body(
                "\"version\":\"2\",\"base\":\"" + foreign + "\"",
                issuerFrom("https://a.example/issuer", "base")));
    assertThat(notFound.status()).isEqualTo(404);
    assertThat(notFound.code()).isEqualTo("POLICY_NOT_FOUND");

    assertThat(
            api.post(DRAFTS, DRAFTS, token, "text/plain", "{}".getBytes(StandardCharsets.UTF_8))
                .code())
        .isEqualTo("UNSUPPORTED_MEDIA_TYPE");
    assertThat(
            api.post(
                    DRAFTS,
                    DRAFTS,
                    token,
                    "application/json; charset=utf-8",
                    "{}".getBytes(StandardCharsets.UTF_8))
                .code())
        .isEqualTo("DRAFT_REQUEST_INVALID");
    byte[] large = new byte[DraftApi.MAX_BODY_BYTES + 1];
    java.util.Arrays.fill(large, (byte) ' ');
    ApiHarness.Answer tooLarge = draft(token, large);
    assertThat(tooLarge.status()).isEqualTo(413);
    assertThat(tooLarge.code()).isEqualTo("DRAFT_TOO_LARGE");
    assertThat(api.postChunked(DRAFTS, DRAFTS, token, large).code()).isEqualTo("DRAFT_TOO_LARGE");
  }

  @Test
  void onlyPolicyAdministratorsMayDraftAndNothingIsFetchedOtherwise() {
    int before = keys.requests.size();
    byte[] request =
        body(
            "\"id\":\"" + P + "\",\"version\":\"1\"",
            jwksIssuer("https://a.example/issuer", keysUrl("/a.json")));
    String evaluator = gateway.es256(claims(NOW, "eve", org(), List.of("ova:evaluate")));

    ApiHarness.Answer forbidden = draft(evaluator, request);
    ApiHarness.Answer unauthenticated = draft("not-a-token", request);

    assertThat(forbidden.status()).isEqualTo(403);
    assertThat(forbidden.code()).isEqualTo("ROLE_MISSING");
    assertThat(unauthenticated.status()).isEqualTo(401);
    assertThat(keys.requests).hasSize(before);

    Javalin closed = OvaServer.create(0, () -> true, OpenApiDocument.loadAsJson()).start();
    try {
      ApiHarness.Answer answer =
          new ApiHarness(closed).post(DRAFTS, DRAFTS, null, "application/json", request);
      assertThat(answer.code()).isEqualTo("GATEWAY_NOT_CONFIGURED");
    } finally {
      closed.stop();
    }
  }

  @Test
  void anUnreachableStoreIs503() throws IOException {
    PGSimpleDataSource unreachable = new PGSimpleDataSource();
    try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
      unreachable.setURL("jdbc:postgresql://127.0.0.1:" + socket.getLocalPort() + "/ova");
    }
    Javalin down = server(new PolicyStore(unreachable, clock, UUID::randomUUID));
    try {
      ApiHarness.Answer answer =
          new ApiHarness(down)
              .post(
                  DRAFTS,
                  DRAFTS,
                  admin(org()),
                  "application/json",
                  body(
                      "\"id\":\"" + P + "\",\"version\":\"1\"",
                      issuerFrom("https://a.example/issuer", "ofc")));
      assertThat(answer.status()).isEqualTo(503);
      assertThat(answer.code()).isEqualTo("STORE_UNAVAILABLE");
      assertThat(answer.header("Retry-After")).isNotNull();
    } finally {
      down.stop();
    }
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8)
        .replace("+", "%20")
        .replace("*", "%2A")
        .replace("%7E", "~");
  }

  /** A small policy with fresh keys, for a version of another organisation. */
  static final class TestPoliciesForDrafts {
    private TestPoliciesForDrafts() {}

    static byte[] policy(String id) throws Exception {
      ECKey key = ec("https://a.example/issuer#k1");
      ObjectNode jwk = (ObjectNode) ApiHarness.JSON.readTree(key.toPublicJWK().toJSONString());
      jwk.remove("kid");
      return ("{\"specVersion\":\"0.3-draft\",\"type\":\"TrustPolicy\",\"id\":\""
              + id
              + "\",\"version\":\"1\",\"trustedIssuers\":[{\"issuer\":\"https://a.example/issuer\","
              + "\"keys\":[{\"id\":\"https://a.example/issuer#k1\",\"algorithm\":\"ES256\",\"key\":"
              + jwk
              + "}],\"allowedDefinitions\":["
              + definition
              + "]}]}")
          .getBytes(StandardCharsets.UTF_8);
    }
  }
}
