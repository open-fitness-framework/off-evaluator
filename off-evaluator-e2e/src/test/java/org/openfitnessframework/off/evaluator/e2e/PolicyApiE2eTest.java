package org.openfitnessframework.off.evaluator.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * PROJ-5 through the built image (AC-38): gateway tokens signed with ES256 and RS256 keys made at
 * test time; caller, publishing, listing, reading, diffing and retiring; the answers 401, 403, 404,
 * 409, 413 and 422. Every answer is validated against {@code /openapi.json}.
 */
class PolicyApiE2eTest {

  private static final String CALLER = "/v1/caller";
  private static final String POLICIES = "/v1/policies";
  private static final String VERSIONS = "/v1/policies/versions";
  private static final String VERSION = "/v1/policies/sha256/{hex}";
  private static final String CONTENT = "/v1/policies/sha256/{hex}/content";
  private static final String RETIRE = "/v1/policies/sha256/{hex}/retire";
  private static final String DIFF = "/v1/policies/sha256/{hex}/diff";
  private static final String BOTH = "ova:evaluate ova:policy-admin";

  private static E2eGateway gateway;
  private static String jwk;

  @BeforeAll
  static void gatewayKeysAreFetched() throws Exception {
    gateway = E2eGateway.get();
    ECKey issuerKey = new ECKeyGenerator(Curve.P_256).generate();
    jwk =
        "{\"kty\":\"EC\",\"crv\":\"P-256\",\"x\":\""
            + issuerKey.getX()
            + "\",\"y\":\""
            + issuerKey.getY()
            + "\"}";
    // the OVA fetches the JWKS in the background and once more for an unknown kid (at most every
    // 30 s); wait until it has the test gateway's keys
    String token = gateway.es256(E2eGateway.claims("probe", "org-probe", null));
    long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
    E2eClient.Answer answer = E2eClient.get(CALLER, CALLER, token);
    while (answer.status() != 200 && System.nanoTime() < deadline) {
      Thread.sleep(2_000);
      answer = E2eClient.get(CALLER, CALLER, token);
    }
    assertThat(answer.status())
        .as(
            "the OVA fetched the test gateway's JWKS: "
                + new String(answer.bytes(), StandardCharsets.UTF_8))
        .isEqualTo(200);
  }

  private static String org() {
    return "e2e-" + UUID.randomUUID();
  }

  private static byte[] policy(String id, String version, String extra) {
    return ("{\"specVersion\":\"0.3-draft\",\"type\":\"TrustPolicy\",\"id\":\""
            + id
            + "\",\"version\":\""
            + version
            + "\",\"trustedIssuers\":[{\"issuer\":\"https://a.example/issuer\",\"keys\":[{\"id\":"
            + "\"https://a.example/issuer#k1\",\"algorithm\":\"ES256\",\"key\":"
            + jwk
            + "}],\"allowedDefinitions\":[{\"id\":\"https://defs.example/d1\",\"digest\":"
            + "{\"algorithm\":\"sha-256\",\"value\":\""
            + sha256("https://defs.example/d1".getBytes(StandardCharsets.UTF_8))
            + "\"}}]}]"
            + extra
            + "}")
        .getBytes(StandardCharsets.UTF_8);
  }

  private static String sha256(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String path(String template, String hex) {
    return template.replace("{hex}", hex);
  }

  private static String q(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  @Test
  void callerWithAndWithoutRolesWithBothKeyTypes() {
    String org = org();
    JsonNode both =
        E2eClient.get(CALLER, CALLER, gateway.es256(E2eGateway.claims("alice", org, BOTH))).json();
    assertThat(both.path("sub").asString()).isEqualTo("alice");
    assertThat(both.path("organisation").asString()).isEqualTo(org);
    assertThat(both.path("roles").path("evaluate").asBoolean()).isTrue();
    assertThat(both.path("roles").path("policyAdmin").asBoolean()).isTrue();

    JsonNode none =
        E2eClient.get(CALLER, CALLER, gateway.rs256(E2eGateway.claims("bob", org, null))).json();
    assertThat(none.path("sub").asString()).isEqualTo("bob");
    assertThat(none.path("roles").path("evaluate").asBoolean()).isFalse();
    assertThat(none.path("roles").path("policyAdmin").asBoolean()).isFalse();

    JsonNode evaluate =
        E2eClient.get(
                CALLER,
                CALLER,
                gateway.rs256(E2eGateway.claims("carol", org, List.of("ova:evaluate"))))
            .json();
    assertThat(evaluate.path("roles").path("evaluate").asBoolean()).isTrue();
    assertThat(evaluate.path("roles").path("policyAdmin").asBoolean()).isFalse();
  }

  @Test
  void refusedTokensAre401() {
    String org = org();
    var expired = E2eGateway.claims("alice", org, BOTH);
    expired.put("exp", java.time.Instant.now().getEpochSecond() - 120);
    var wrongAudience = E2eGateway.claims("alice", org, BOTH);
    wrongAudience.put("aud", "someone-else");
    for (String token : List.of("garbage", gateway.es256(expired), gateway.rs256(wrongAudience))) {
      E2eClient.Answer answer = E2eClient.get(CALLER, CALLER, token);
      assertThat(answer.status()).isEqualTo(401);
      assertThat(answer.code()).isEqualTo("AUTHENTICATION_FAILED");
      assertThat(answer.header("WWW-Authenticate")).isEqualTo("Bearer");
    }
    assertThat(E2eClient.get(POLICIES, POLICIES, null).status()).isEqualTo(401);
  }

  @Test
  void publishListReadDiffAndRetire() {
    String org = org();
    String admin = gateway.es256(E2eGateway.claims("alice", org, BOTH));
    String evaluator = gateway.rs256(E2eGateway.claims("erin", org, "ova:evaluate"));
    String id = "https://org.example/policies/e2e";
    byte[] first = policy(id, "1", "");
    byte[] second = policy(id, "2", ",\"maxAssessmentAgeSeconds\":3600");

    E2eClient.Answer created = E2eClient.post(POLICIES, POLICIES, admin, "application/json", first);
    assertThat(created.status()).isEqualTo(201);
    String one = sha256(first);
    assertThat(created.header("Location")).isEqualTo("/v1/policies/sha256/" + one);
    assertThat(created.json().path("kind").asString()).isEqualTo("published");
    assertThat(created.json().path("addedBy").asString()).isEqualTo("alice");
    assertThat(E2eClient.post(POLICIES, POLICIES, admin, "application/json", first).status())
        .isEqualTo(200);
    String two =
        E2eClient.post(POLICIES, POLICIES, admin, "application/json; charset=utf-8", second)
            .json()
            .path("digest")
            .path("value")
            .asString();
    assertThat(two).isEqualTo(sha256(second));

    JsonNode policies = E2eClient.get(POLICIES, POLICIES, evaluator).json();
    assertThat(policies.path("items").size()).isEqualTo(1);
    assertThat(policies.path("items").get(0).path("newest").path("version").asString())
        .isEqualTo("2");
    assertThat(policies.path("items").get(0).path("versionCount").asInt()).isEqualTo(2);

    JsonNode page =
        E2eClient.get(VERSIONS, VERSIONS + "?id=" + q(id) + "&limit=1", evaluator).json();
    assertThat(page.path("items").get(0).path("version").asString()).isEqualTo("2");
    assertThat(page.path("items").get(0).has("addedBy")).isFalse();
    JsonNode next =
        E2eClient.get(
                VERSIONS,
                VERSIONS + "?id=" + q(id) + "&limit=1&cursor=" + page.path("next").asString(),
                evaluator)
            .json();
    assertThat(next.path("items").get(0).path("version").asString()).isEqualTo("1");
    assertThat(next.has("next")).isFalse();

    JsonNode metadata = E2eClient.get(VERSION, path(VERSION, one), evaluator).json();
    assertThat(metadata.path("id").asString()).isEqualTo(id);
    assertThat(metadata.path("size").asInt()).isEqualTo(first.length);
    assertThat(E2eClient.get(CONTENT, path(CONTENT, one), evaluator).bytes()).isEqualTo(first);

    JsonNode diff = E2eClient.get(DIFF, path(DIFF, one) + "?to=" + two, evaluator).json();
    assertThat(diff.path("samePolicy").asBoolean()).isTrue();
    assertThat(diff.path("changes").size()).isEqualTo(2);
    JsonNode candidate =
        E2eClient.post(DIFF, path(DIFF, two), evaluator, "application/json", second).json();
    assertThat(candidate.path("noChangeInContent").asBoolean()).isTrue();

    E2eClient.Answer retired = E2eClient.post(RETIRE, path(RETIRE, two), admin, null, null);
    assertThat(retired.status()).isEqualTo(200);
    assertThat(retired.json().path("alreadyRetired").asBoolean()).isFalse();
    assertThat(
            E2eClient.post(RETIRE, path(RETIRE, two), admin, null, null)
                .json()
                .path("alreadyRetired")
                .asBoolean())
        .isTrue();
    assertThat(
            E2eClient.get(POLICIES, POLICIES, evaluator)
                .json()
                .path("items")
                .get(0)
                .path("newest")
                .path("version")
                .asString())
        .isEqualTo("1");
  }

  @Test
  void errorAnswers() {
    String org = org();
    String admin = gateway.es256(E2eGateway.claims("alice", org, BOTH));
    String id = "https://org.example/policies/errors";
    byte[] bytes = policy(id, "1", "");
    String digest = sha256(bytes);
    assertThat(E2eClient.post(POLICIES, POLICIES, admin, "application/json", bytes).status())
        .isEqualTo(201);

    String noRole = gateway.rs256(E2eGateway.claims("dave", org, null));
    E2eClient.Answer forbidden = E2eClient.get(POLICIES, POLICIES, noRole);
    assertThat(forbidden.status()).isEqualTo(403);
    assertThat(forbidden.code()).isEqualTo("ROLE_MISSING");
    String evaluator = gateway.es256(E2eGateway.claims("erin", org, List.of("ova:evaluate")));
    assertThat(E2eClient.post(POLICIES, POLICIES, evaluator, "application/json", bytes).status())
        .isEqualTo(403);

    String otherOrg = gateway.es256(E2eGateway.claims("alice", org(), BOTH));
    E2eClient.Answer notFound = E2eClient.get(VERSION, path(VERSION, digest), otherOrg);
    assertThat(notFound.status()).isEqualTo(404);
    assertThat(notFound.code()).isEqualTo("POLICY_NOT_FOUND");

    E2eClient.Answer conflict =
        E2eClient.post(
            POLICIES,
            POLICIES,
            admin,
            "application/json",
            policy(id, "1", ",\"maxAssessmentAgeSeconds\":60"));
    assertThat(conflict.status()).isEqualTo(409);
    assertThat(conflict.code()).isEqualTo("VERSION_CONFLICT");
    assertThat(conflict.json().path("storedDigest").path("value").asString()).isEqualTo(digest);

    byte[] tooLarge = new byte[16 * 1024 * 1024 + 1];
    java.util.Arrays.fill(tooLarge, (byte) ' ');
    E2eClient.Answer large =
        E2eClient.post(POLICIES, POLICIES, admin, "application/json", tooLarge);
    assertThat(large.status()).isEqualTo(413);
    assertThat(large.code()).isEqualTo("POLICY_TOO_LARGE");

    E2eClient.Answer invalid =
        E2eClient.post(
            POLICIES,
            POLICIES,
            admin,
            "application/json",
            "{\"type\":\"FitnessProfile\"}".getBytes(StandardCharsets.UTF_8));
    assertThat(invalid.status()).isEqualTo(422);
    assertThat(invalid.code()).isEqualTo("POLICY_INVALID");
    assertThat(invalid.json().path("violations").size()).isPositive();

    assertThat(E2eClient.post(POLICIES, POLICIES, admin, "text/plain", bytes).status())
        .isEqualTo(415);
    assertThat(E2eClient.get(POLICIES, POLICIES + "?limit=0", admin).code())
        .isEqualTo("INVALID_LIMIT");
    assertThat(E2eClient.get(VERSION, path(VERSION, "ABC"), admin).code())
        .isEqualTo("INVALID_DIGEST");
  }
}
