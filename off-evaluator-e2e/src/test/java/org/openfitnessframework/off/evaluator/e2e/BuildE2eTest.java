package org.openfitnessframework.off.evaluator.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

/**
 * PROJ-11 through the built image: builds through the stub OFC's search (profiles by purpose,
 * reports by asset), the returned request posted again, an unreachable OFC, 1,000 listed reports
 * within 15 s (AC-37) and {@code ova build-and-evaluate} from the image. Every answer of the API is
 * validated against {@code /openapi.json}; reports are signed with keys made at test time.
 */
class BuildE2eTest {

  private static final String BUILD = "/v1/evaluations:build";
  private static final String EVALUATIONS = "/v1/evaluations";
  private static final String POLICIES = "/v1/policies";
  private static final String ASSET = "https://data.city.example/buildings";
  private static final String PURPOSE = "https://purposes.example.org/3d-city-model";
  private static final String VALID_FROM = "2026-11-02T10:00:00Z";
  private static final String REPORTS = "https://validator.example/reports/built-";

  private static E2eGateway gateway;
  private static E2eAppendix appendix;
  private static String evaluator;

  @TempDir Path dir;

  @BeforeAll
  static void policyIsPublished() throws Exception {
    gateway = E2eGateway.get();
    appendix = new E2eAppendix();
    String org = "e2e-build-" + UUID.randomUUID();
    evaluator = gateway.es256(E2eGateway.claims("erin", org, List.of("ova:evaluate")));
    String admin = gateway.rs256(E2eGateway.claims("alice", org, List.of("ova:policy-admin")));
    // the OVA fetches the JWKS in the background; wait until it has the test gateway's keys
    long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
    E2eClient.Answer caller = E2eClient.get("/v1/caller", "/v1/caller", evaluator);
    while (caller.status() != 200 && System.nanoTime() < deadline) {
      Thread.sleep(2_000);
      caller = E2eClient.get("/v1/caller", "/v1/caller", evaluator);
    }
    assertThat(caller.status()).as("the OVA fetched the test gateway's JWKS").isEqualTo(200);
    E2eClient.Answer published =
        E2eClient.post(POLICIES, POLICIES, admin, "application/json", appendix.policy);
    assertThat(published.status()).as(text(published.bytes())).isEqualTo(201);
  }

  @BeforeEach
  void freshListings() {
    E2eOfc.get();
    E2eOfc.clearListings();
    E2eOfc.listProfile(PURPOSE, E2eAppendix.PROFILE_ID, "1.0.0", appendix.profile);
  }

  private static String text(byte[] bytes) {
    return new String(bytes, StandardCharsets.UTF_8);
  }

  /** A build body by purpose with the members AC-3 names, the policy by id alone. */
  private static byte[] body(String id) {
    return ("{\"subject\":{\"assetId\":\""
            + ASSET
            + "\",\"representationId\":\"https://data.city.example/buildings/geopackage\","
            + "\"snapshotId\":\"https://data.city.example/buildings/snapshots/2026-11-01\","
            + "\"digestKind\":\"content\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":"
            + "\"94cb6a728b545adccb461ebb4f34088002a6dd57160f4e8203c07e1f11ad0df6\"}},"
            + "\"purpose\":\""
            + PURPOSE
            + "\",\"trustPolicy\":{\"id\":\""
            + E2eAppendix.POLICY_ID
            + "\"},\"evaluatedAt\":\""
            + E2eAppendix.EVALUATED_AT
            + "\",\"id\":\""
            + id
            + "\"}")
        .getBytes(StandardCharsets.UTF_8);
  }

  private static E2eClient.Answer build(byte[] body) {
    return E2eClient.post(BUILD, BUILD, evaluator, "application/json", body);
  }

  @Test
  void aBuildByPurposeIsFitAndItsRequestReRunsToTheSameResult() {
    String hex = E2eOfc.listReport(ASSET, appendix.report(REPORTS + "fit"), VALID_FROM);

    E2eClient.Answer answer = build(body("https://city.example/evaluations/e2e-built-1"));

    assertThat(answer.status()).as(text(answer.bytes())).isEqualTo(200);
    assertThat(answer.header("Cache-Control")).isEqualTo("no-store");
    JsonNode decision = answer.json().path("decision");
    assertThat(decision.path("result").asString()).as(decision.toString()).isEqualTo("FIT");
    assertThat(decision.path("limitations").get(0).asString())
        .startsWith("Evidence set discovered by the evaluator");
    JsonNode request = answer.json().path("request");
    assertThat(request.path("reportResources").get(0).path("id").asString())
        .endsWith("/ofc/artifacts/sha256/" + hex);
    JsonNode discovery = answer.json().path("record").path("discovery");
    assertThat(discovery.path("profile").path("by").asString()).isEqualTo("purpose");
    assertThat(discovery.path("reports").path("pinned").asInt()).isEqualTo(1);

    // AC-25: the returned request, posted as a supplied request
    byte[] again = E2eClient.JSON.writeValueAsBytes(request);
    E2eClient.Answer supplied =
        E2eClient.post(EVALUATIONS, EVALUATIONS, evaluator, "application/json", again);
    assertThat(supplied.status()).as(text(supplied.bytes())).isEqualTo(200);
    assertThat(supplied.json().path("decision").path("result").asString()).isEqualTo("FIT");
  }

  @Test
  void anUnreachableOfcIs503WithRetryAfter() {
    E2eOfc.get().stop();
    try {
      E2eClient.Answer answer = build(body("https://city.example/evaluations/e2e-built-2"));

      assertThat(answer.status()).as(text(answer.bytes())).isEqualTo(503);
      assertThat(answer.code()).isEqualTo("OFC_UNAVAILABLE");
      assertThat(answer.header("Retry-After")).isNotNull();
    } finally {
      E2eOfc.get();
    }
  }

  @Test
  void ac37AThousandListedReportsAreAnsweredWithin15Seconds() {
    for (int n = 0; n < 1000; n++) {
      E2eOfc.listReport(
          ASSET, appendix.largeReport(REPORTS + "load-" + n, 2048, appendix.signer), VALID_FROM);
    }

    long start = System.nanoTime();
    E2eClient.Answer answer = build(body("https://city.example/evaluations/e2e-built-load"));
    Duration took = Duration.ofNanos(System.nanoTime() - start);

    assertThat(answer.status()).as(text(answer.bytes())).isEqualTo(200);
    JsonNode reports = answer.json().path("record").path("discovery").path("reports");
    assertThat(reports.path("listed").asInt()).isEqualTo(1000);
    assertThat(reports.path("pinned").asInt()).isEqualTo(1000);
    System.out.println("AC-37: 1,000 reports of about 2 KiB built and evaluated in " + took);
    assertThat(took).isLessThan(Duration.ofSeconds(15));
  }

  @Test
  void buildAndEvaluateRunsFromTheImage() throws Exception {
    E2eOfc.listReport(ASSET, appendix.report(REPORTS + "cli"), VALID_FROM);
    Files.write(dir.resolve("policy.json"), appendix.policy);
    String input =
        text(body("https://city.example/evaluations/e2e-built-cli"))
            .replace(",\"trustPolicy\":{\"id\":\"" + E2eAppendix.POLICY_ID + "\"}", "");
    Files.writeString(dir.resolve("build.json"), input);
    String ofc =
        "http://127.0.0.1:" + System.getenv().getOrDefault("E2E_OFC_PORT", "18444") + "/ofc/";

    E2eCli.Run run =
        E2eCli.ova(
            dir,
            Map.of("OVA_FETCH_ALLOWED_HOSTS", "127.0.0.1"),
            "build-and-evaluate",
            "--input",
            "build.json",
            "--policy",
            "policy.json",
            "--ofc",
            ofc,
            "--decided-at",
            "2026-11-28T12:00:05Z",
            "--json");

    assertThat(run.exit()).as(run.stderr()).isZero();
    JsonNode answer = E2eClient.JSON.readTree(run.stdout());
    assertThat(answer.path("decision").path("decidedAt").asString())
        .isEqualTo("2026-11-28T12:00:05Z");
    assertThat(answer.path("request").path("reportResources").size()).isEqualTo(1);
    assertThat(answer.path("record").path("discovery").path("reports").path("pinned").asInt())
        .isEqualTo(1);
    assertThat(run.stderr()).doesNotContain("\"keys\"");

    E2eCli.Run unreachable =
        E2eCli.ova(
            dir,
            Map.of("OVA_FETCH_ALLOWED_HOSTS", "127.0.0.1"),
            "build-and-evaluate",
            "--input",
            "build.json",
            "--policy",
            "policy.json",
            "--ofc",
            "http://127.0.0.1:1/ofc/");
    assertThat(unreachable.exit()).as(unreachable.stderr()).isEqualTo(3);
    assertThat(unreachable.stderr()).contains("OFC_UNAVAILABLE");
  }
}
