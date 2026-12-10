package org.openfitnessframework.off.evaluator.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The policy CLI (PROJ-15, AC-26) against the test environment: {@code ova policy draft} and {@code
 * publish} run from the image under test. Gateway tokens and issuer keys are generated at test
 * time; the issuer JWKS is served by the E2E run as in PROJ-8's E2E tests. No output may hold a
 * token.
 */
class PolicyCliE2eTest {

  private static final String CALLER = "/v1/caller";

  private static E2eGateway gateway;
  private static String jwksUrl;
  private static String definition;

  @TempDir Path dir;

  @BeforeAll
  static void prepare() throws Exception {
    gateway = E2eGateway.get();
    E2eOfc.get();
    String run = UUID.randomUUID().toString();
    ECKey key =
        new ECKeyGenerator(Curve.P_256).keyID("https://issuer-cli.e2e.test/keys#1").generate();
    jwksUrl =
        E2eGateway.serveIssuerFile(
            "cli-" + run + ".json", "{\"keys\":[" + key.toPublicJWK().toJSONString() + "]}");
    definition =
        "{\"id\":\"https://defs.e2e.test/cli\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
            + sha256("https://defs.e2e.test/cli".getBytes(StandardCharsets.UTF_8))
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

  private static String admin(String org) {
    return gateway.es256(E2eGateway.claims("admin", org, "ova:policy-admin"));
  }

  private static String sha256(byte[] bytes) throws Exception {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
  }

  private static String api() {
    String base = E2eClient.baseUrl();
    return base.endsWith("/") ? base : base + "/";
  }

  /** Runs {@code ova policy …} with the OVA's URL and the token in a file of the folder. */
  private E2eCli.Run ova(String token, String... args) throws Exception {
    Files.writeString(dir.resolve("token"), token + "\n");
    E2eCli.Run run =
        E2eCli.ova(dir, Map.of("OVA_API_URL", api(), "OVA_API_TOKEN_FILE", "token"), args);
    assertThat(run.stdout() + run.stderr()).doesNotContain(token);
    return run;
  }

  private void write(String name, String content) throws Exception {
    Files.writeString(dir.resolve(name), content);
  }

  private String request(String id, String keys) {
    return "{\"id\":\""
        + id
        + "\",\"version\":\"1\",\"trustedIssuers\":[{\"issuer\":\"https://issuer-cli.e2e.test\","
        + "\"keys\":"
        + keys
        + ",\"allowedDefinitions\":["
        + definition
        + "]}]}";
  }

  /** Drafts a policy from the served JWKS into {@code policy.json}. */
  private String draftToFile(String token) throws Exception {
    String id = "https://org.e2e.test/policies/cli-" + UUID.randomUUID();
    write("request.json", request(id, "{\"from\":\"jwks\",\"url\":\"" + jwksUrl + "\"}"));
    E2eCli.Run draft =
        ova(token, "policy", "draft", "--request", "request.json", "--out", "policy.json");
    assertThat(draft.exit()).as(draft.stderr()).isZero();
    assertThat(draft.stdout()).contains("Draft written to policy.json").contains("Diff: no base");
    return id;
  }

  @Test
  void aDraftWrittenToOutIsPublishedUnchangedThenAlreadyStored() throws Exception {
    String token = admin("e2e-" + UUID.randomUUID());
    String id = draftToFile(token);
    byte[] file = Files.readAllBytes(dir.resolve("policy.json"));

    E2eCli.Run published = ova(token, "policy", "publish", "policy.json");

    assertThat(published.exit()).as(published.stderr()).isZero();
    assertThat(published.stdout())
        .startsWith("published\n")
        .contains("id: " + id)
        .contains("digest: sha-256 " + sha256(file));

    E2eCli.Run again = ova(token, "policy", "publish", "--json", "policy.json");
    assertThat(again.exit()).as(again.stderr()).isZero();
    JsonNode stored = E2eClient.JSON.readTree(again.stdout());
    assertThat(stored.path("created").asBoolean()).isFalse();
    assertThat(stored.path("digest").path("value").asString()).isEqualTo(sha256(file));
    E2eCli.Run text = ova(token, "policy", "publish", "policy.json");
    assertThat(text.stdout()).startsWith("already stored\n");
  }

  @Test
  void anotherFileWithTheSameVersionIsAVersionConflict() throws Exception {
    String token = admin("e2e-" + UUID.randomUUID());
    draftToFile(token);
    assertThat(ova(token, "policy", "publish", "policy.json").exit()).isZero();
    ObjectNode changed = (ObjectNode) E2eClient.JSON.readTree(dir.resolve("policy.json").toFile());
    changed.put("maxAssessmentAgeSeconds", 60);
    write("changed.json", E2eClient.JSON.writeValueAsString(changed));

    E2eCli.Run conflict = ova(token, "policy", "publish", "changed.json");

    assertThat(conflict.exit()).isEqualTo(1);
    assertThat(conflict.stderr()).contains("(VERSION_CONFLICT)").contains("stored digest: sha-256");
  }

  @Test
  void anInvalidPolicyIsRefusedWithItsViolations() throws Exception {
    write("invalid.json", "{\"specVersion\":\"0.3-draft\",\"type\":\"TrustPolicy\"}");

    E2eCli.Run invalid =
        ova(admin("e2e-" + UUID.randomUUID()), "policy", "publish", "invalid.json");

    assertThat(invalid.exit()).isEqualTo(1);
    assertThat(invalid.stderr()).contains("(POLICY_INVALID)").contains("MISSING_MEMBER");
  }

  @Test
  void aDraftThatCannotBeBuiltListsItsIssues() throws Exception {
    write("request.json", request("https://org.e2e.test/p", "{\"from\":\"ofc\"}"));

    E2eCli.Run failed =
        ova(
            admin("e2e-" + UUID.randomUUID()),
            "policy",
            "draft",
            "--request",
            "request.json",
            "--out",
            "policy.json");

    assertThat(failed.exit()).isEqualTo(1);
    assertThat(failed.stderr()).contains("(DRAFT_FAILED)").contains("issues:");
    assertThat(dir.resolve("policy.json")).doesNotExist();
  }

  @Test
  void aTokenWithoutThePolicyAdminRoleIsForbidden() throws Exception {
    write("request.json", request("https://org.e2e.test/p", "{\"from\":\"ofc\"}"));
    String evaluator = gateway.es256(E2eGateway.claims("bob", "e2e-x", "ova:evaluate"));

    E2eCli.Run forbidden = ova(evaluator, "policy", "draft", "--json", "--request", "request.json");

    assertThat(forbidden.exit()).isEqualTo(1);
    assertThat(forbidden.stderr()).contains("the OVA refused the call: 403 ");
  }

  @Test
  void aWrongTokenIsUnauthenticated() throws Exception {
    // signed by a key the gateway does not publish, generated now
    ECKey stranger = new ECKeyGenerator(Curve.P_256).generate();
    JWSObject jws =
        new JWSObject(
            new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(E2eGateway.EC_KID).build(),
            new Payload(
                E2eClient.JSON.writeValueAsString(
                    E2eGateway.claims("admin", "e2e-y", "ova:policy-admin"))));
    jws.sign(new ECDSASigner(stranger));
    write("invalid.json", "{}");

    E2eCli.Run unauthenticated = ova(jws.serialize(), "policy", "publish", "invalid.json");

    assertThat(unauthenticated.exit()).isEqualTo(1);
    assertThat(unauthenticated.stderr()).contains("the OVA refused the call: 401 ");
  }

  @Test
  void anUnreachableApiExits3() throws Exception {
    write("token", "t");
    write("invalid.json", "{}");

    E2eCli.Run unreachable =
        E2eCli.ova(
            dir,
            Map.of("OVA_API_TOKEN_FILE", "token"),
            "policy",
            "publish",
            "--api",
            "http://127.0.0.1:1/",
            "invalid.json");

    assertThat(unreachable.exit()).isEqualTo(3);
    assertThat(unreachable.stderr()).contains("could not be reached at http://127.0.0.1:1/");
  }
}
