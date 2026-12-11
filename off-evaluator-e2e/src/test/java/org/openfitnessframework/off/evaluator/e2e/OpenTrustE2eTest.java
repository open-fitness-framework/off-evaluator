package org.openfitnessframework.off.evaluator.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

/**
 * PROJ-12 through the image: {@code ova build-and-evaluate --open-trust --policy-out} against the
 * stub OFC with the issuers' JWKS served over {@code https} by this run (AC-26), the saved request
 * and policy re-run with {@code ova evaluate}, and 1,000 reports from 10 issuers within 20 s
 * (AC-27). Issuer keys, the test CA and the TLS certificate are made at test time.
 */
class OpenTrustE2eTest {

  private static final String ASSET = "https://data.city.example/buildings";
  private static final String PURPOSE = "https://purposes.example.org/3d-city-model";
  private static final String VALID_FROM = "2026-11-02T10:00:00Z";
  private static final String REPORTS = "https://validator.example/reports/open-";
  private static final String SENTENCE =
      " Open trust: no curated trust policy was applied; every issuer of these reports with a"
          + " usable EC P-256 key was trusted for the profile's definitions.";
  private static final String DECIDED_AT = "2026-11-28T12:00:05Z";

  @TempDir Path dir;

  private E2eAppendix appendix;
  private E2eIssuers issuers;

  @BeforeEach
  void start() throws Exception {
    appendix = new E2eAppendix();
    issuers = E2eIssuers.start(dir);
    E2eOfc.get();
    E2eOfc.clearListings();
    E2eOfc.listProfile(PURPOSE, E2eAppendix.PROFILE_ID, "1.0.0", appendix.profile);
    // the definitions the profile uses, as mounted into the OVA of the E2E environment
    Path definitions = Files.createDirectory(dir.resolve("definitions"));
    Path source =
        Path.of(
            Objects.requireNonNullElse(
                System.getenv("E2E_DEFINITIONS_DIR"), "../deploy/test-definitions"));
    try (DirectoryStream<Path> files = Files.newDirectoryStream(source, "*.json")) {
      for (Path file : files) {
        Files.copy(file, definitions.resolve(String.valueOf(file.getFileName())));
      }
    }
    String input =
        "{\"subject\":{\"assetId\":\""
            + ASSET
            + "\",\"representationId\":\"https://data.city.example/buildings/geopackage\","
            + "\"snapshotId\":\"https://data.city.example/buildings/snapshots/2026-11-01\","
            + "\"digestKind\":\"content\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":"
            + "\"94cb6a728b545adccb461ebb4f34088002a6dd57160f4e8203c07e1f11ad0df6\"}},"
            + "\"purpose\":\""
            + PURPOSE
            + "\",\"evaluatedAt\":\""
            + E2eAppendix.EVALUATED_AT
            + "\",\"id\":\"https://city.example/evaluations/e2e-open\"}";
    Files.writeString(dir.resolve("build.json"), input);
  }

  @AfterEach
  void stop() {
    issuers.close();
  }

  private static String ofc() {
    return "http://127.0.0.1:" + System.getenv().getOrDefault("E2E_OFC_PORT", "18444") + "/ofc/";
  }

  private static Map<String, String> environment() {
    return Map.of(
        "OVA_FETCH_ALLOWED_HOSTS",
        "127.0.0.1," + E2eIssuers.HOST,
        "OVA_FETCH_CA_FILE",
        E2eIssuers.CA_FILE);
  }

  private E2eCli.Run buildAndEvaluate(String... more) throws Exception {
    List<String> args = new ArrayList<>();
    args.addAll(
        List.of(
            "build-and-evaluate",
            "--input",
            "build.json",
            "--open-trust",
            "--policy-out",
            "open-trust.json",
            "--ofc",
            ofc(),
            "--definitions",
            "definitions",
            "--decided-at",
            DECIDED_AT));
    args.addAll(List.of(more));
    return E2eCli.ova(dir, environment(), args.toArray(String[]::new));
  }

  private static List<String> limitations(JsonNode decision) {
    List<String> out = new ArrayList<>();
    decision.path("limitations").forEach(l -> out.add(l.asString()));
    return out;
  }

  @Test
  void ac26OpenTrustFromTheImageIsFitAndTheSavedRequestReRuns() throws Exception {
    E2eIssuers.Issuer issuer = issuers.issuer("one");
    byte[] report =
        appendix.report(REPORTS + "cli", "0.987", issuer.signer(), "", issuer.uri(), issuer.kid());
    String hex = E2eOfc.listReport(ASSET, report, VALID_FROM, issuer.uri());

    E2eCli.Run run = buildAndEvaluate("--json");

    assertThat(run.exit()).as(run.stderr()).isZero();
    JsonNode answer = E2eClient.JSON.readTree(run.stdout());
    JsonNode decision = answer.path("decision");
    assertThat(decision.path("result").asString()).as(decision.toString()).isEqualTo("FIT");
    String statement = decision.path("limitations").get(0).asString();
    assertThat(statement).startsWith("Evidence set discovered by the evaluator").endsWith(SENTENCE);
    JsonNode pinned = answer.path("request").path("trustPolicy");
    assertThat(pinned.path("id").asString()).isEqualTo("urn:ova:open-trust");
    byte[] policy = Files.readAllBytes(dir.resolve("open-trust.json"));
    assertThat(E2eOfc.sha256(policy)).isEqualTo(pinned.path("digest").path("value").asString());
    JsonNode openTrust = answer.path("record").path("openTrust");
    assertThat(openTrust.path("policy").asString()).isEqualTo("generated");
    assertThat(openTrust.path("issuers").get(0).path("issuer").asString()).isEqualTo(issuer.uri());
    // no key material and no key id in the log (AC-21)
    assertThat(run.stderr()).doesNotContain("\"kty\"", issuer.kid());

    // the saved request and policy, evaluated again from the image
    Files.write(
        dir.resolve("request.json"), E2eClient.JSON.writeValueAsBytes(answer.path("request")));
    Files.write(dir.resolve("report.jws"), report);
    Files.write(dir.resolve("profile.json"), appendix.profile);
    E2eCli.Run again =
        E2eCli.ova(
            dir,
            Map.of(),
            "evaluate",
            "--json",
            "--request",
            "request.json",
            "--policy",
            "open-trust.json",
            "--file",
            "report.jws",
            "--file",
            "profile.json",
            "--definitions",
            "definitions",
            "--decided-at",
            DECIDED_AT);
    assertThat(again.exit()).as(again.stderr()).isZero();
    JsonNode rerun = E2eClient.JSON.readTree(again.stdout()).path("decision");
    assertThat(rerun.path("result").asString()).isEqualTo("FIT");
    List<String> built = limitations(decision);
    List<String> offline = limitations(rerun);
    assertThat(offline.subList(1, offline.size())).isEqualTo(built.subList(1, built.size()));
    assertThat(hex).isNotBlank();
  }

  @Test
  void ac27AThousandReportsFromTenIssuersExitWithin20Seconds() throws Exception {
    List<E2eIssuers.Issuer> ten = new ArrayList<>();
    for (int i = 0; i < 10; i++) {
      ten.add(issuers.issuer("load-" + i));
    }
    for (int n = 0; n < 1000; n++) {
      E2eIssuers.Issuer issuer = ten.get(n % 10);
      byte[] report =
          appendix.largeReport(
              REPORTS + "load-" + n, 2048, issuer.signer(), issuer.uri(), issuer.kid());
      E2eOfc.listReport(ASSET, report, VALID_FROM, issuer.uri());
    }

    long start = System.nanoTime();
    E2eCli.Run run = buildAndEvaluate("--json");
    Duration took = Duration.ofNanos(System.nanoTime() - start);

    assertThat(run.exit()).as(run.stderr()).isZero();
    JsonNode answer = E2eClient.JSON.readTree(run.stdout());
    assertThat(answer.path("record").path("discovery").path("reports").path("pinned").asInt())
        .isEqualTo(1000);
    JsonNode trusted = answer.path("record").path("openTrust").path("issuers");
    assertThat(trusted).hasSize(10);
    trusted.forEach(i -> assertThat(i.path("trusted").asBoolean()).isTrue());
    System.out.println(
        "PROJ-12 AC-27: 1,000 reports of about 2 KiB from 10 issuers, open trust from the command line,"
            + " exited in "
            + took);
    assertThat(took).isLessThan(Duration.ofSeconds(20));
  }
}
