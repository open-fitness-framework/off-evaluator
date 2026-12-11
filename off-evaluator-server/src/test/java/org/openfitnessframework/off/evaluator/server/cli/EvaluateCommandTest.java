package org.openfitnessframework.off.evaluator.server.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.evaluator.server.Appendix;
import picocli.CommandLine;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class EvaluateCommandTest {

  private static final Instant NOW = Instant.parse("2026-11-28T12:00:05.600Z");
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final UUID UUID_1 = UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e");

  private static Appendix appendix;

  @TempDir Path dir;

  private Path definitions;
  private Path policy;
  private Path profile;
  private final Map<String, String> env = new HashMap<>();
  private ByteArrayOutputStream out = new ByteArrayOutputStream();
  private final StringWriter err = new StringWriter();

  @BeforeAll
  static void keys() {
    appendix = new Appendix();
  }

  @BeforeEach
  void files() throws IOException {
    definitions = Files.createDirectory(dir.resolve("definitions"));
    Files.write(definitions.resolve("completeness.json"), appendix.completeness);
    Files.write(definitions.resolve("conformity.json"), appendix.conformity);
    policy = write("policy.json", appendix.policy);
    profile = write("profile.json", appendix.profile);
  }

  private Path write(String name, byte[] bytes) throws IOException {
    return Files.write(dir.resolve(name), bytes);
  }

  private int run(String... args) {
    return run(out, args);
  }

  private int run(OutputStream stdout, String... args) {
    CommandLine line =
        new CommandLine(
            new EvaluateCommand(env, Clock.fixed(NOW, ZoneOffset.UTC), () -> UUID_1, stdout));
    line.setErr(new PrintWriter(err, true));
    line.setOut(new PrintWriter(err, true));
    return line.execute(args);
  }

  private String stdout() {
    return out.toString(StandardCharsets.UTF_8);
  }

  private JsonNode json() {
    return JSON.readTree(out.toByteArray());
  }

  /** A request pinning the policy and the given reports, written as request.json. */
  private Path request(List<ArtifactRef> reports) throws IOException {
    return write("request.json", appendix.request(appendix.policyRef(), reports));
  }

  private List<String> args(Path request, Path... files) {
    List<String> args = new ArrayList<>();
    args.addAll(
        List.of(
            "--request",
            request.toString(),
            "--policy",
            policy.toString(),
            "--definitions",
            definitions.toString()));
    for (Path file : files) {
      args.add("--file");
      args.add(file.toString());
    }
    return args;
  }

  private int run(List<String> args, String... more) {
    List<String> all = new ArrayList<>(args);
    all.addAll(List.of(more));
    return run(all.toArray(String[]::new));
  }

  @Test
  void ac1Ac8FitAsJsonFromFilesOnly() throws IOException {
    byte[] report = appendix.report("https://validator.example/reports/r1");
    Path reportFile = write("report.jwt", report);
    Path request =
        request(List.of(Appendix.ref("https://validator.example/reports/r1.jwt", report)));

    assertThat(run(args(request, profile, reportFile), "--json")).isZero();

    assertThat(stdout()).endsWith("}\n").doesNotContain("}\n{");
    JsonNode body = json();
    assertThat(body.propertyNames()).containsExactly("decision", "request", "record");
    JsonNode decision = body.path("decision");
    assertThat(decision.path("result").asString()).isEqualTo("FIT");
    assertThat(decision.path("id").asString()).isEqualTo("urn:uuid:" + UUID_1);
    assertThat(decision.path("decidedAt").asString()).isEqualTo("2026-11-28T12:00:05Z");
    assertThat(decision.path("evaluator").path("id").asString())
        .isEqualTo("https://open-fitness-framework.org/ova");
    assertThat(decision.path("evaluator").path("version").asString()).isEqualTo("unknown");
    assertThat(decision.path("request").path("digest").path("value").asString())
        .isEqualTo(Appendix.sha(Files.readAllBytes(request)).value());
    assertThat(body.path("request")).isEqualTo(JSON.readTree(Files.readAllBytes(request)));
    JsonNode artifacts = body.path("record").path("resolution").path("artifacts");
    assertThat(artifacts.findValues("source"))
        .extracting(JsonNode::asString)
        .containsExactly("supplied", "policy-store", "supplied");
    assertThat(artifacts.findValues("asked").stream().flatMap(a -> a.findValues("source").stream()))
        .allMatch(s -> s.asString().equals("supplied") || s.asString().equals("policy-store"));
    assertThat(body.path("record").path("trustPolicy").path("state").asString())
        .isEqualTo("authorized");
    assertThat(err.toString()).isEmpty();
  }

  @Test
  void ac9SummaryForNotFit() throws IOException {
    byte[] report =
        appendix.report(
            "https://validator.example/reports/low", "900", "1000", "0.9", appendix.signer);
    Path reportFile = write("report.jwt", report);
    Path request =
        request(List.of(Appendix.ref("https://validator.example/reports/low.jwt", report)));

    assertThat(run(args(request, profile, reportFile))).isZero();

    assertThat(stdout())
        .startsWith("Result: NOT_FIT\n")
        .contains("Decision: urn:uuid:" + UUID_1 + "\n")
        .contains("Decided at: 2026-11-28T12:00:05Z\n")
        .contains("Requirements:\n  schema: PASS")
        .contains("  height-completeness: FAIL")
        .contains("Reports:\n  https://validator.example/reports/low.jwt: accepted\n")
        .contains("Limitations:\n  ");
  }

  @Test
  void ac2Ac12MissingReportGivesNotAssessableAndFailUnlessFitExits4() throws IOException {
    ArtifactRef missing = Appendix.ref("https://validator.example/reports/m.jwt", new byte[] {7});
    Path request = request(List.of(missing));

    assertThat(run(args(request, profile), "--fail-unless-fit")).isEqualTo(4);

    assertThat(stdout())
        .startsWith("Result: NOT_ASSESSABLE\n")
        .contains("  https://validator.example/reports/m.jwt: excluded (REPORT_UNAVAILABLE)");
  }

  @Test
  void ac12FitWithFailUnlessFitExits0() throws IOException {
    byte[] report = appendix.report("https://validator.example/reports/r1");
    Path reportFile = write("report.jwt", report);
    Path request =
        request(List.of(Appendix.ref("https://validator.example/reports/r1.jwt", report)));

    assertThat(run(args(request, profile, reportFile), "--fail-unless-fit")).isZero();
    assertThat(stdout()).startsWith("Result: FIT\n");
  }

  @Test
  void ac2MissingProfileIsAnEvaluationErrorWithExit0() throws IOException {
    Path request = request(List.of());

    assertThat(run(args(request), "--json")).isZero();

    JsonNode decision = json().path("decision");
    assertThat(decision.path("evaluationStatus").asString()).isEqualTo("error");
    assertThat(decision.path("errors").get(0).path("code").asString()).isEqualTo("INVALID_PROFILE");
  }

  /** PROJ-14, AC-3: a policy pinned by a location id is authorized by the file's digest. */
  @Test
  void aPolicyPinnedByALocationIsAuthorizedByTheDigestOfAPolicyFile() throws IOException {
    byte[] report = appendix.report("https://validator.example/reports/r1");
    Path reportFile = write("report.jwt", report);
    ArtifactRef byLocation =
        new ArtifactRef(Appendix.POLICY_ID + "/3.json", appendix.policyRef().digest());
    Path request =
        write(
            "request.json",
            appendix.request(
                byLocation,
                List.of(Appendix.ref("https://validator.example/reports/r1.jwt", report))));

    assertThat(run(args(request, profile, reportFile), "--json")).isZero();

    JsonNode body = json();
    assertThat(body.path("decision").path("result").asString()).isEqualTo("FIT");
    JsonNode policyEntry = body.path("record").path("trustPolicy");
    assertThat(policyEntry.path("id").asString()).isEqualTo(byLocation.id());
    assertThat(policyEntry.path("state").asString()).isEqualTo("authorized");
    assertThat(
            body.path("record")
                .path("resolution")
                .path("artifacts")
                .get(1)
                .path("source")
                .asString())
        .isEqualTo("policy-store");
  }

  @Test
  void ac2PolicyNotAmongThePolicyFilesGivesPolicyUnavailable() throws IOException {
    Path other = write("other-policy.json", appendix.policyVersion("4"));
    Path request = request(List.of());

    int code =
        run(
            "--request",
            request.toString(),
            "--policy",
            other.toString(),
            "--file",
            profile.toString(),
            "--file",
            policy.toString(),
            "--fail-unless-fit");

    assertThat(code).isEqualTo(4);
    assertThat(stdout())
        .startsWith("Result: evaluation error (")
        .contains("POLICY_UNAVAILABLE")
        .contains("Requirements: none\n");
  }

  @Test
  void ec1UnusedPolicyFileChangesNothing() throws IOException {
    Path request = request(List.of());
    Path other = write("other-policy.json", appendix.policyVersion("4"));
    assertThat(run(args(request, profile), "--json")).isZero();
    JsonNode without = json();
    out = new ByteArrayOutputStream();

    assertThat(run(args(request, profile), "--json", "--policy", other.toString())).isZero();

    assertThat(json()).isEqualTo(without);
  }

  @Test
  void ec2Ec3DuplicateAndOversizedFiles() throws IOException {
    Path request = request(List.of());
    Path big = write("big.bin", new byte[16 * 1024 * 1024 + 1]);

    assertThat(
            run(
                args(request, profile, profile, big),
                "--json",
                "--decided-at",
                "2026-11-28T12:00:00Z"))
        .isZero();

    JsonNode unused = json().path("record").path("resolution").path("unusedFiles");
    assertThat(unused).hasSize(1);
    assertThat(unused.get(0).path("size").asLong()).isEqualTo(16L * 1024 * 1024 + 1);
  }

  @Test
  void ac3InvalidPolicyFilesExit2BeforeEvaluating() throws IOException {
    Path request = request(List.of());
    Path invalid =
        write("invalid.json", "{\"type\":\"TrustPolicy\"}".getBytes(StandardCharsets.UTF_8));

    assertThat(run("--request", request.toString(), "--policy", invalid.toString())).isEqualTo(2);
    assertThat(err.toString())
        .contains("ova evaluate: --policy " + invalid + ": not a trust policy: ")
        .doesNotContain("TrustPolicy\"");
    assertThat(stdout()).isEmpty();

    Path big = write("big.json", new byte[16 * 1024 * 1024 + 1]);
    assertThat(run("--request", request.toString(), "--policy", big.toString())).isEqualTo(2);
    assertThat(err.toString()).contains(big + ": larger than 16 MiB");

    Path missing = dir.resolve("missing.json");
    assertThat(run("--request", request.toString(), "--policy", missing.toString())).isEqualTo(2);
    assertThat(err.toString()).contains("--policy " + missing + ": not a readable file");
  }

  @Test
  void unreadableRequestOrFileExits2() throws IOException {
    Path request = request(List.of());
    assertThat(run("--request", dir.toString(), "--policy", policy.toString())).isEqualTo(2);
    assertThat(err.toString()).contains("--request " + dir + ": not a readable file");
    assertThat(run(args(request, dir.resolve("nope.jwt")))).isEqualTo(2);
    assertThat(err.toString()).contains("--file " + dir.resolve("nope.jwt"));
  }

  @Test
  void ac4DefinitionsFromTheOptionTheEnvironmentOrNone() throws IOException {
    Path request = request(List.of());
    env.put("OVA_DEFINITIONS_DIR", definitions.toString());
    assertThat(run("--request", request.toString(), "--policy", policy.toString(), "--json"))
        .isZero();
    assertThat(json().path("record").path("definitions")).isEmpty();

    out = new ByteArrayOutputStream();
    assertThat(
            run(
                "--request",
                request.toString(),
                "--policy",
                policy.toString(),
                "--file",
                profile.toString(),
                "--json"))
        .isZero();
    assertThat(json().path("record").path("definitions").findValues("support"))
        .extracting(JsonNode::asString)
        .containsExactly("plugin", "generic-only");

    env.clear();
    out = new ByteArrayOutputStream();
    assertThat(
            run(
                "--request",
                request.toString(),
                "--policy",
                policy.toString(),
                "--file",
                profile.toString(),
                "--json"))
        .isZero();
    assertThat(json().path("record").path("definitions").findValues("support"))
        .extracting(JsonNode::asString)
        .containsExactly("unsupported", "unsupported");
  }

  @Test
  void ac4RefusedDefinitionsExit2() throws IOException {
    Path request = request(List.of());
    Files.writeString(definitions.resolve("broken.json"), "{");

    assertThat(run(args(request))).isEqualTo(2);
    assertThat(err.toString())
        .contains("ova evaluate: --definitions " + definitions + ": broken.json");

    env.put("OVA_DEFINITIONS_DIR", dir.resolve("none").toString());
    assertThat(run("--request", request.toString(), "--policy", policy.toString())).isEqualTo(2);
    assertThat(err.toString()).contains("OVA_DEFINITIONS_DIR: the folder does not exist");
  }

  @Test
  void ac5SettingsAsInProj7() throws IOException {
    Path request = request(List.of());
    env.put("OVA_EVALUATOR_ID", "https://ova.example/eu");
    env.put("OVA_VERSION", "1.2.3");
    env.put("OVA_EVALUATION_MAX_TOTAL_BYTES", "16777216");
    assertThat(run(args(request, profile), "--json")).isZero();
    assertThat(json().path("decision").path("evaluator").path("id").asString())
        .isEqualTo("https://ova.example/eu");
    assertThat(json().path("decision").path("evaluator").path("version").asString())
        .isEqualTo("1.2.3");

    env.put("OVA_EVALUATOR_ID", "not a uri");
    assertThat(run(args(request))).isEqualTo(2);
    assertThat(err.toString()).contains("OVA_EVALUATOR_ID must be an absolute URI");

    env.remove("OVA_EVALUATOR_ID");
    env.put("OVA_EVALUATION_MAX_TOTAL_BYTES", "1000");
    assertThat(run(args(request))).isEqualTo(2);
    assertThat(err.toString()).contains("OVA_EVALUATION_MAX_TOTAL_BYTES must be from");
    env.put("OVA_EVALUATION_MAX_TOTAL_BYTES", "64MiB");
    assertThat(run(args(request))).isEqualTo(2);
  }

  @Test
  void ac6DecidedAtRules() throws IOException {
    Path request = request(List.of());
    assertThat(run(args(request, profile), "--json", "--decided-at", "2026-12-01T00:00:00Z"))
        .isZero();
    assertThat(json().path("decision").path("decidedAt").asString())
        .isEqualTo("2026-12-01T00:00:00Z");

    assertThat(run(args(request), "--decided-at", "2026-12-01 00:00")).isEqualTo(2);
    assertThat(err.toString()).contains("--decided-at must be a timestamp");

    assertThat(run(args(request), "--decided-at", "2026-11-01T00:00:00Z")).isEqualTo(2);
    assertThat(err.toString()).contains("--decided-at is earlier than the request's evaluatedAt");
  }

  @Test
  void ac6Ec4EvaluatedAtInTheFuture() throws IOException {
    String future =
        new String(appendix.request(appendix.policyRef(), List.of()), StandardCharsets.UTF_8)
            .replace(Appendix.EVALUATED_AT, "2026-11-28T12:01:10Z");
    Path request = write("request.json", future.getBytes(StandardCharsets.UTF_8));

    assertThat(run(args(request))).isEqualTo(2);
    assertThat(err.toString()).contains("pass --decided-at");
    assertThat(stdout()).isEmpty();

    assertThat(run(args(request, profile), "--json", "--decided-at", "2026-11-28T12:01:10Z"))
        .isZero();
    assertThat(json().path("decision").path("decidedAt").asString())
        .isEqualTo("2026-11-28T12:01:10Z");

    out = new ByteArrayOutputStream();
    String skew = future.replace("2026-11-28T12:01:10Z", "2026-11-28T12:01:00Z");
    write("request.json", skew.getBytes(StandardCharsets.UTF_8));
    assertThat(run(args(request, profile), "--json")).isZero();
    assertThat(json().path("decision").path("decidedAt").asString())
        .isEqualTo("2026-11-28T12:01:00Z");
  }

  @Test
  void ec5RequestThatIsNotJson() throws IOException {
    Path request = write("request.json", "not json".getBytes(StandardCharsets.UTF_8));

    assertThat(run(args(request), "--json")).isZero();
    JsonNode body = json();
    assertThat(body.path("decision").path("errors").get(0).path("code").asString())
        .isEqualTo("INVALID_REQUEST");
    assertThat(body.path("request").isNull()).isTrue();

    out = new ByteArrayOutputStream();
    assertThat(run(args(request), "--fail-unless-fit")).isEqualTo(4);
    assertThat(stdout()).startsWith("Result: evaluation error (INVALID_REQUEST)\n");
  }

  @Test
  void ac10NoContentOnStderr() throws IOException {
    Path request =
        write("request.json", "{\"secret\":\"s3cr3t-content\"}".getBytes(StandardCharsets.UTF_8));
    Path badPolicy =
        write("bad.json", "{\"secret\":\"policy-content\"}".getBytes(StandardCharsets.UTF_8));

    assertThat(run("--request", request.toString(), "--policy", badPolicy.toString())).isEqualTo(2);
    assertThat(err.toString()).doesNotContain("s3cr3t").doesNotContain("policy-content");
  }

  @Test
  void ac11UsageErrorsExit2AndInternalErrorsExit1() throws IOException {
    assertThat(run("--policy", policy.toString())).isEqualTo(2);
    assertThat(run("--request", "r.json")).isEqualTo(2);
    assertThat(run("--request", "r.json", "--policy", "p.json", "--unknown")).isEqualTo(2);

    Path request = request(List.of());
    OutputStream broken =
        new OutputStream() {
          @Override
          public void write(int b) throws IOException {
            throw new IOException("stdout closed");
          }
        };
    assertThat(run(broken, args(request, profile).toArray(String[]::new))).isEqualTo(1);
    assertThat(err.toString()).contains("ova evaluate: internal error: java.io.IOException");
  }

  @Test
  void ac13HelpListsOptionsExitCodesAndAnExample() {
    StringWriter help = new StringWriter();
    CommandLine line = Ova.commandLine(Map.of());
    line.setOut(new PrintWriter(help, true));
    assertThat(line.execute("evaluate", "--help")).isZero();
    assertThat(help.toString())
        .contains("--request=<file>")
        .contains("--policy=<file>")
        .contains("--file=<file>")
        .contains("--definitions=<dir>")
        .contains("--decided-at=<time>")
        .contains("--json")
        .contains("--fail-unless-fit")
        .contains("Exit codes:")
        .contains("  0   A decision was made")
        .contains("  1   Internal error")
        .contains("  2   Invalid usage")
        .contains("  4   With --fail-unless-fit")
        .contains("Example:")
        .contains("ova evaluate --request request.json");

    StringWriter top = new StringWriter();
    CommandLine ova = Ova.commandLine(Map.of());
    ova.setOut(new PrintWriter(top, true));
    assertThat(ova.execute("--help")).isZero();
    assertThat(top.toString())
        .contains("evaluate")
        .contains("  4   ova evaluate and ova build-and-evaluate --fail-unless-fit");
  }

  @Test
  void ac14RunsThroughTheOvaEntryPoint() throws IOException {
    Path request = request(List.of());
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    CommandLine line = Ova.commandLine(Map.of(), stdout);
    line.setErr(new PrintWriter(err, true));

    int code =
        line.execute(
            "evaluate",
            "--request",
            request.toString(),
            "--policy",
            policy.toString(),
            "--file",
            profile.toString(),
            "--decided-at",
            "2026-11-28T12:00:00Z");

    assertThat(code).isZero();
    assertThat(stdout.toString(StandardCharsets.UTF_8)).startsWith("Result: ");
  }
}
