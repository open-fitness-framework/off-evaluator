package org.openfitnessframework.off.evaluator.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Policy drafts (PROJ-8, AC-27) against the running OVA: issuer keys (EC P-256 with {@code https}
 * kids and one RSA key) are generated at test time and served as JWKS over {@code http} on the
 * allowlisted {@code e2e-gateway.test}; the stub OFC lists no issuer. Every answer is validated
 * against {@code openapi.yaml} by {@link E2eClient}.
 */
class PolicyDraftE2eTest {

  private static final String CALLER = "/v1/caller";
  private static final String POLICIES = "/v1/policies";
  private static final String DRAFTS = "/v1/policies/drafts";

  private static E2eGateway gateway;
  private static String jwksUrl;
  private static String otherJwksUrl;
  private static String privateJwksUrl;
  private static String definition;

  @BeforeAll
  static void prepare() throws Exception {
    gateway = E2eGateway.get();
    E2eOfc.get();
    String run = UUID.randomUUID().toString();
    jwksUrl =
        E2eGateway.serveIssuerFile(
            "a-" + run + ".json",
            jwks(
                ec("https://issuer-a.e2e.test/keys#1"),
                new RSAKeyGenerator(2048).keyID("https://issuer-a.e2e.test/keys#rsa").generate(),
                ec("https://issuer-a.e2e.test/keys#2")));
    otherJwksUrl =
        E2eGateway.serveIssuerFile(
            "b-" + run + ".json", jwks(ec("https://issuer-b.e2e.test/keys#1")));
    // a JWKS that wrongly publishes a private key: generated now, never committed
    privateJwksUrl =
        E2eGateway.serveIssuerFile(
            "private-" + run + ".json",
            "{\"keys\":[" + ec("https://issuer-p.e2e.test/keys#1").toJSONString() + "]}");
    definition =
        "{\"id\":\"https://defs.e2e.test/d1\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
            + sha256("https://defs.e2e.test/d1")
            + "\"}}";
    String token = admin("org-probe");
    long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
    E2eClient.Answer answer = E2eClient.get(CALLER, CALLER, token);
    while (answer.status() != 200 && System.nanoTime() < deadline) {
      Thread.sleep(2_000);
      answer = E2eClient.get(CALLER, CALLER, token);
    }
    assertThat(answer.status()).as("the OVA fetched the test gateway's JWKS").isEqualTo(200);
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

  private static String sha256(String text) throws Exception {
    return HexFormat.of()
        .formatHex(
            MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
  }

  /** The allowlisted host of the issuer files on port 1, where nothing listens. */
  private static String unreachable() {
    java.net.URI files = java.net.URI.create(E2eGateway.ISSUER_FILES);
    return files.getScheme() + "://" + files.getHost() + ":1/jwks.json";
  }

  private static String org() {
    return "e2e-" + UUID.randomUUID();
  }

  private static String admin(String org) {
    return gateway.es256(E2eGateway.claims("admin", org, "ova:policy-admin"));
  }

  private static String issuer(String issuer, String keys) {
    return "{\"issuer\":\""
        + issuer
        + "\",\"keys\":"
        + keys
        + ",\"allowedDefinitions\":["
        + definition
        + "]}";
  }

  private static String fromJwks(String url) {
    return "{\"from\":\"jwks\",\"url\":\"" + url + "\"}";
  }

  private static byte[] body(String head, String... issuers) {
    return ("{" + head + ",\"trustedIssuers\":[" + String.join(",", issuers) + "]}")
        .getBytes(StandardCharsets.UTF_8);
  }

  private static E2eClient.Answer draft(String token, byte[] body) {
    return E2eClient.post(DRAFTS, DRAFTS, token, "application/json", body);
  }

  private static JsonNode ok(E2eClient.Answer answer) {
    assertThat(answer.status())
        .as(new String(answer.bytes(), StandardCharsets.UTF_8))
        .isEqualTo(200);
    return answer.json();
  }

  private static String publish(String token, JsonNode policy) {
    E2eClient.Answer answer =
        E2eClient.post(
            POLICIES,
            POLICIES,
            token,
            "application/json",
            E2eClient.JSON.writeValueAsBytes(policy));
    assertThat(answer.status())
        .as(new String(answer.bytes(), StandardCharsets.UTF_8))
        .isEqualTo(201);
    return answer.json().path("digest").path("value").asString();
  }

  @Test
  void draftsFromAJwksWithANoteForTheRsaKeyAndPublishesItUnchanged() {
    String token = admin(org());
    String id = "https://org.e2e.test/policies/" + UUID.randomUUID();

    JsonNode answer =
        ok(
            draft(
                token,
                body(
                    "\"id\":\"" + id + "\",\"version\":\"1\"",
                    issuer("https://issuer-a.e2e.test", fromJwks(jwksUrl)))));

    JsonNode keys = answer.path("policy").path("trustedIssuers").get(0).path("keys");
    assertThat(keys.size()).isEqualTo(2);
    assertThat(keys.get(0).path("id").asString()).isEqualTo("https://issuer-a.e2e.test/keys#1");
    assertThat(keys.get(0).path("key").propertyNames())
        .containsExactlyInAnyOrder("kty", "crv", "x", "y");
    assertThat(answer.path("notes").get(0).path("code").asString()).isEqualTo("KEY_NOT_P256");
    assertThat(answer.path("notes").get(0).path("kid").asString())
        .isEqualTo("https://issuer-a.e2e.test/keys#rsa");
    assertThat(answer.path("diff").isNull()).isTrue();
    assertThat(E2eClient.get(POLICIES, POLICIES, token).json().path("items").size())
        .as("a draft stores nothing")
        .isZero();

    assertThat(publish(token, answer.path("policy"))).hasSize(64);
  }

  @Test
  void anIssuerTheOfcDirectoryDoesNotListFails() {
    E2eClient.Answer answer =
        draft(
            admin(org()),
            body(
                "\"id\":\"https://org.e2e.test/p\",\"version\":\"1\"",
                issuer("https://unlisted.e2e.test/issuer", "{\"from\":\"ofc\"}")));

    assertThat(answer.status()).isEqualTo(422);
    assertThat(answer.code()).isEqualTo("DRAFT_FAILED");
    assertThat(answer.json().path("issues").get(0).path("code").asString())
        .isEqualTo("NOT_IN_OFC_DIRECTORY");
  }

  @Test
  void aDraftWithABaseKeepsOneIssuerRemovesAnotherAndShowsTheDiff() {
    String token = admin(org());
    String id = "https://org.e2e.test/policies/" + UUID.randomUUID();
    String base =
        publish(
            token,
            ok(draft(
                    token,
                    body(
                        "\"id\":\"" + id + "\",\"version\":\"1\"",
                        issuer("https://issuer-a.e2e.test", fromJwks(jwksUrl)),
                        issuer("https://issuer-b.e2e.test", fromJwks(otherJwksUrl)))))
                .path("policy"));

    JsonNode answer =
        ok(
            draft(
                token,
                body(
                    "\"version\":\"2\",\"base\":\"" + base + "\"",
                    issuer("https://issuer-a.e2e.test", "{\"from\":\"base\"}"))));

    JsonNode issuers = answer.path("policy").path("trustedIssuers");
    assertThat(issuers.size()).isEqualTo(1);
    assertThat(issuers.get(0).path("issuer").asString()).isEqualTo("https://issuer-a.e2e.test");
    assertThat(answer.path("diff").path("from").path("digest").path("value").asString())
        .isEqualTo(base);
    assertThat(answer.path("diff").path("changes").size()).isGreaterThanOrEqualTo(2);
    assertThat(answer.path("policy").path("id").asString()).isEqualTo(id);
    assertThat(publish(token, answer.path("policy"))).isNotEqualTo(base);
  }

  @Test
  void failsWithEveryIssueForAnUnreachableJwksAndAPrivateKey() {
    E2eClient.Answer answer =
        draft(
            admin(org()),
            body(
                "\"id\":\"https://org.e2e.test/p\",\"version\":\"1\"",
                issuer("https://unreachable.e2e.test", fromJwks(unreachable())),
                issuer("https://private.e2e.test", fromJwks(privateJwksUrl))));

    assertThat(answer.status()).isEqualTo(422);
    assertThat(answer.code()).isEqualTo("DRAFT_FAILED");
    JsonNode issues = answer.json().path("issues");
    assertThat(issues.size()).isEqualTo(2);
    assertThat(issues.get(0).path("code").asString()).isEqualTo("JWKS_UNAVAILABLE");
    assertThat(issues.get(1).path("code").asString()).isEqualTo("JWKS_PRIVATE_KEY");
  }

  @Test
  void refusesBadRequestsForeignBasesOtherRolesLargeBodiesAndOtherMediaTypes() {
    String org = org();
    String token = admin(org);
    byte[] valid =
        body(
            "\"id\":\"https://org.e2e.test/p\",\"version\":\"1\"",
            issuer("https://issuer-a.e2e.test", fromJwks(jwksUrl)));

    E2eClient.Answer invalid =
        draft(token, "{\"version\":1,\"extra\":true}".getBytes(StandardCharsets.UTF_8));
    assertThat(invalid.status()).isEqualTo(400);
    assertThat(invalid.code()).isEqualTo("DRAFT_REQUEST_INVALID");
    assertThat(invalid.json().path("violations").size()).isGreaterThanOrEqualTo(3);

    String evaluator = gateway.es256(E2eGateway.claims("eve", org, "ova:evaluate"));
    E2eClient.Answer forbidden = draft(evaluator, valid);
    assertThat(forbidden.status()).isEqualTo(403);
    assertThat(forbidden.code()).isEqualTo("ROLE_MISSING");

    String other = admin(org());
    String foreign =
        publish(
            other,
            ok(draft(
                    other,
                    body(
                        "\"id\":\"https://org.e2e.test/foreign\",\"version\":\"1\"",
                        issuer("https://issuer-b.e2e.test", fromJwks(otherJwksUrl)))))
                .path("policy"));
    E2eClient.Answer notFound =
        draft(
            token,
            body(
                "\"version\":\"2\",\"base\":\"" + foreign + "\"",
                issuer("https://issuer-b.e2e.test", "{\"from\":\"base\"}")));
    assertThat(notFound.status()).isEqualTo(404);
    assertThat(notFound.code()).isEqualTo("POLICY_NOT_FOUND");

    byte[] large = new byte[1024 * 1024 + 1];
    java.util.Arrays.fill(large, (byte) ' ');
    E2eClient.Answer tooLarge = draft(token, large);
    assertThat(tooLarge.status()).isEqualTo(413);
    assertThat(tooLarge.code()).isEqualTo("DRAFT_TOO_LARGE");

    E2eClient.Answer mediaType = E2eClient.post(DRAFTS, DRAFTS, token, "text/plain", valid);
    assertThat(mediaType.status()).isEqualTo(415);
    assertThat(mediaType.code()).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
  }
}
