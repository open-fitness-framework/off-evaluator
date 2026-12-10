package org.openfitnessframework.off.evaluator.conformance;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.DecisionError;
import org.openfitnessframework.off.core.model.ExcludedTraceEntry;
import org.openfitnessframework.off.core.model.FitnessDecision;
import org.openfitnessframework.off.core.model.RequirementResult;

class AdapterTest {

  private static Appendix appendix;

  @TempDir Path dir;

  private final ByteArrayOutputStream err = new ByteArrayOutputStream();
  private final ByteArrayOutputStream stdout = new ByteArrayOutputStream();
  private PrintStream originalOut = System.out;
  private Path out;

  @BeforeAll
  static void keys() {
    appendix = new Appendix();
  }

  @BeforeEach
  void captureStdout() {
    originalOut = System.out;
    System.setOut(new PrintStream(stdout, true, StandardCharsets.UTF_8));
    out = dir.resolve("out").resolve("result.json");
  }

  @AfterEach
  void restoreStdout() {
    System.setOut(originalOut);
    // AC-20: stdout stays empty in every run
    assertThat(stdout.toByteArray()).isEmpty();
  }

  private int run(String... args) {
    return new Adapter(new PrintStream(err, true, StandardCharsets.UTF_8)).run(args);
  }

  private String stderr() {
    return err.toString(StandardCharsets.UTF_8);
  }

  private int evaluate(Path caseDir) throws IOException {
    Files.createDirectories(out.getParent());
    return run("evaluate", "--case", caseDir.toString(), "--out", out.toString());
  }

  private FitnessDecision decision() throws IOException {
    byte[] bytes = Files.readAllBytes(out);
    JsonValue json = OffJson.parse(bytes).value();
    // AC-20: written as JCS
    assertThat(Jcs.write(json).value()).isEqualTo(bytes);
    assertThat(((JsonObject) json).members()).doesNotContainKeys("record", "decision");
    return FitnessDecision.read(bytes).value();
  }

  private Path caseDir(SampleCase sample) {
    return sample.write(dir.resolve("case"));
  }

  private static List<String> errors(FitnessDecision decision) {
    return decision.errors().stream().map(DecisionError::code).toList();
  }

  @Test
  void ac16Info() throws IOException {
    Files.createDirectories(out.getParent());
    assertThat(run("info", "--out", out.toString())).isZero();

    String expected =
        "{\"classes\":[\"core-evaluator\"],\"extensions\":[],\"genericSupport\":\"case-declared\","
            + "\"name\":\"off-evaluator\",\"protocolVersion\":1,\"specVersion\":\"0.3-draft\","
            + "\"supportedDefinitions\":[{\"digest\":{\"algorithm\":\"sha-256\",\"value\":"
            + "\"9e2efca934af8ac63cd33de17381b3641b0ef24031fb6eeb06e216d3099e282d\"},"
            + "\"id\":\"https://defs.example.org/off/attribute-completeness/1.0\"}],"
            + "\"version\":\""
            + AdapterInfo.VERSION
            + "\"}";
    assertThat(Files.readString(out, StandardCharsets.UTF_8)).isEqualTo(expected);
    assertThat(AdapterInfo.VERSION).matches("\\d+\\.\\d+\\.\\d+.*");
    assertThat(stderr()).isEmpty();
  }

  @Test
  void ac17Ac19Ac22FitIsDeterministic() throws IOException {
    SampleCase sample = SampleCase.appendixA(appendix);
    ArtifactRef report = sample.report("r1.jwt", appendix.report("https://validator.example/r1"));
    byte[] request = appendix.request(appendix.policyRef(), List.of(report));
    Path caseDir = caseDir(sample.request(request));

    assertThat(evaluate(caseDir)).isZero();
    byte[] first = Files.readAllBytes(out);
    FitnessDecision decision = decision();
    assertThat(evaluate(caseDir)).isZero();

    assertThat(Files.readAllBytes(out)).isEqualTo(first);
    assertThat(decision.result()).hasToString("FIT");
    assertThat(decision.request())
        .isEqualTo(
            new ArtifactRef(
                "https://evaluator.example/requests/case.json", Digests.sha256(request)));
    assertThat(decision.id()).isEqualTo("urn:ova:decision:" + Digests.sha256(request).value());
    assertThat(decision.decidedAt()).hasToString(Appendix.EVALUATED_AT);
    assertThat(decision.evaluator().id()).isEqualTo("https://open-fitness-framework.org/ova");
    assertThat(decision.evaluator().version()).isEqualTo(AdapterInfo.VERSION);
    assertThat(stderr()).isEmpty();
  }

  @Test
  void notFitFromALowValue() throws IOException {
    SampleCase sample = SampleCase.appendixA(appendix);
    ArtifactRef report =
        sample.report(
            "low.jwt",
            appendix.report(
                "https://validator.example/low", "900", "1000", "0.9", appendix.signer));

    assertThat(
            evaluate(
                caseDir(sample.request(appendix.request(appendix.policyRef(), List.of(report))))))
        .isZero();

    assertThat(decision().result()).hasToString("NOT_FIT");
  }

  @Test
  void notAssessableWithoutReports() throws IOException {
    SampleCase sample = SampleCase.appendixA(appendix);

    assertThat(evaluate(caseDir(sample.request(appendix.request(appendix.policyRef(), List.of())))))
        .isZero();

    assertThat(decision().result()).hasToString("NOT_ASSESSABLE");
  }

  @Test
  void ac18MissingReportIsReportUnavailable() throws IOException {
    SampleCase sample = SampleCase.appendixA(appendix);
    ArtifactRef missing =
        Appendix.ref("https://validator.example/reports/missing.jwt", new byte[] {1});

    assertThat(
            evaluate(
                caseDir(sample.request(appendix.request(appendix.policyRef(), List.of(missing))))))
        .isZero();

    FitnessDecision decision = decision();
    assertThat(decision.result()).hasToString("NOT_ASSESSABLE");
    assertThat(
            decision.requirementResults().stream()
                .flatMap(r -> r.excludedTrace().stream())
                .flatMap(e -> e.reasons().stream()))
        .contains("REPORT_UNAVAILABLE");
  }

  @Test
  void ac17TheAttributeCompletenessPluginChecksTheValue() throws IOException {
    SampleCase sample = SampleCase.appendixA(appendix);
    ArtifactRef wrong =
        sample.report(
            "w.jwt",
            appendix.report("https://validator.example/w", "987", "1000", "0.98", appendix.signer));

    assertThat(
            evaluate(
                caseDir(sample.request(appendix.request(appendix.policyRef(), List.of(wrong))))))
        .isZero();

    RequirementResult height = decision().requirementResults().get(1);
    assertThat(height.excludedTrace())
        .extracting(ExcludedTraceEntry::reasons)
        .containsExactly(List.of("INVALID_VALUE"));
  }

  @Test
  void ac17DefinitionsNotListedAreUnsupported() throws IOException {
    SampleCase sample = SampleCase.appendixA(appendix).definitions(null);

    assertThat(evaluate(caseDir(sample.request(appendix.request(appendix.policyRef(), List.of())))))
        .isZero();

    assertThat(decision().requirementResults())
        .allSatisfy(r -> assertThat(r.reasons()).contains("UNSUPPORTED_DEFINITION"));
  }

  @Test
  void ac18PolicyNotAuthorizedIsPolicyUnavailable() throws IOException {
    byte[] other = appendix.policyVersion("4");
    ArtifactRef otherRef = Appendix.ref(Appendix.POLICY_ID, other);
    SampleCase sample =
        SampleCase.appendixA(appendix)
            .file("other-policy.json", otherRef, other)
            .authorized(List.of(otherRef));

    assertThat(evaluate(caseDir(sample.request(appendix.request(appendix.policyRef(), List.of())))))
        .isZero();

    FitnessDecision decision = decision();
    assertThat(decision.result()).isNull();
    assertThat(errors(decision)).contains("POLICY_UNAVAILABLE");
  }

  @Test
  void ac17WithoutAuthorizedPoliciesTheRequestsPolicyIsAuthorized() throws IOException {
    SampleCase sample = SampleCase.appendixA(appendix).authorized(null);
    ArtifactRef report = sample.report("r1.jwt", appendix.report("https://validator.example/r1"));

    assertThat(
            evaluate(
                caseDir(sample.request(appendix.request(appendix.policyRef(), List.of(report))))))
        .isZero();

    assertThat(decision().result()).hasToString("FIT");
  }

  @Test
  void ac18DefaultPolicyMissingFromTheIndexIsPolicyUnavailable() throws IOException {
    SampleCase sample = new SampleCase(appendix);
    sample.file("profile.json", appendix.profileRef(), appendix.profile);

    assertThat(evaluate(caseDir(sample.request(appendix.request(appendix.policyRef(), List.of())))))
        .isZero();

    assertThat(errors(decision())).contains("POLICY_UNAVAILABLE");
  }

  @Test
  void ec6EmptyAuthorizedPoliciesIsPolicyUnavailable() throws IOException {
    SampleCase sample = SampleCase.appendixA(appendix).authorized(List.of());

    assertThat(evaluate(caseDir(sample.request(appendix.request(appendix.policyRef(), List.of())))))
        .isZero();

    assertThat(errors(decision())).contains("POLICY_UNAVAILABLE");
  }

  @Test
  void ac19RequestsWithoutAValidEvaluatedAt() throws IOException {
    SampleCase sample = SampleCase.appendixA(appendix);
    byte[] bad =
        new String(appendix.request(appendix.policyRef(), List.of()), StandardCharsets.UTF_8)
            .replace(Appendix.EVALUATED_AT, "2026-11-28 12:00")
            .getBytes(StandardCharsets.UTF_8);

    assertThat(evaluate(caseDir(sample.request(bad)))).isZero();

    FitnessDecision decision = decision();
    assertThat(decision.decidedAt()).hasToString("1970-01-01T00:00:00Z");
    assertThat(errors(decision)).contains("INVALID_REQUEST");

    assertThat(CaseEvaluation.evaluatedAt("not json".getBytes(StandardCharsets.UTF_8)))
        .hasToString("1970-01-01T00:00:00Z");
    assertThat(CaseEvaluation.evaluatedAt("[]".getBytes(StandardCharsets.UTF_8)))
        .hasToString("1970-01-01T00:00:00Z");
    assertThat(CaseEvaluation.evaluatedAt("{}".getBytes(StandardCharsets.UTF_8)))
        .hasToString("1970-01-01T00:00:00Z");
    assertThat(CaseEvaluation.evaluatedAt(new byte[16 * 1024 * 1024 + 1]))
        .hasToString("1970-01-01T00:00:00Z");
    assertThat(
            CaseEvaluation.evaluatedAt(
                "{\"evaluatedAt\":\"2026-01-02T03:04:05Z\"}".getBytes(StandardCharsets.UTF_8)))
        .hasToString("2026-01-02T03:04:05Z");
  }

  @Test
  void requestThatIsNotJson() throws IOException {
    SampleCase sample = SampleCase.appendixA(appendix);

    assertThat(evaluate(caseDir(sample.request("not json".getBytes(StandardCharsets.UTF_8)))))
        .isZero();

    assertThat(errors(decision())).containsExactly("INVALID_REQUEST");
  }

  @Test
  void ac17IndexAtAnotherPath() throws IOException {
    SampleCase sample = SampleCase.appendixA(appendix).indexPath("inputs/artifacts.json");

    assertThat(evaluate(caseDir(sample.request(appendix.request(appendix.policyRef(), List.of())))))
        .isZero();

    assertThat(decision().result()).hasToString("NOT_ASSESSABLE");
  }

  @Test
  void ac18IndexedReportsThatAreAbsentOrChangedAreMissing() throws IOException {
    SampleCase sample = SampleCase.appendixA(appendix);
    ArtifactRef absent = sample.report("a.jwt", appendix.report("https://validator.example/a"));
    ArtifactRef changed = sample.report("c.jwt", appendix.report("https://validator.example/c"));
    Path caseDir =
        caseDir(sample.request(appendix.request(appendix.policyRef(), List.of(absent, changed))));
    Files.delete(caseDir.resolve("reports/a.jwt"));
    Files.writeString(caseDir.resolve("reports/c.jwt"), "changed");

    assertThat(evaluate(caseDir)).isZero();

    assertThat(
            decision().requirementResults().stream()
                .flatMap(r -> r.excludedTrace().stream())
                .flatMap(e -> e.reasons().stream())
                .distinct())
        .containsExactly("REPORT_UNAVAILABLE");
  }

  @Test
  void ac21CaseJsonOutsideTheCaseDirectory() throws IOException {
    Path outside = Files.writeString(dir.resolve("outside.json"), "{\"inputs\":{}}");
    Path caseDir = Files.createDirectories(dir.resolve("c"));
    Files.createSymbolicLink(caseDir.resolve("case.json"), outside);

    assertExit2(caseDir, "lies outside the case directory");
  }

  @Test
  void ac15TheProcessWritesNothingToStdout() throws Exception {
    Files.createDirectories(out.getParent());
    Process process =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp",
                System.getProperty("java.class.path"),
                Main.class.getName(),
                "info",
                "--out",
                out.toString())
            .redirectErrorStream(false)
            .start();
    byte[] processOut = process.getInputStream().readAllBytes();
    byte[] processErr = process.getErrorStream().readAllBytes();

    assertThat(process.waitFor()).isZero();
    assertThat(processOut).isEmpty();
    assertThat(processErr).isEmpty();
    assertThat(Files.readString(out, StandardCharsets.UTF_8)).contains("\"core-evaluator\"");

    Process usage =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp",
                System.getProperty("java.class.path"),
                Main.class.getName())
            .start();
    assertThat(usage.getInputStream().readAllBytes()).isEmpty();
    assertThat(usage.waitFor()).isEqualTo(2);
  }

  // --- exit 2: invalid case content and arguments (AC-21) ------------------------------------

  private void assertExit2(Path caseDir, String message) throws IOException {
    assertThat(evaluate(caseDir)).isEqualTo(2);
    assertThat(stderr()).contains(message);
    assertThat(out).doesNotExist();
  }

  @Test
  void ac21NoCaseJson() throws IOException {
    Files.createDirectories(dir.resolve("empty"));
    assertExit2(dir.resolve("empty"), "case.json is missing");
  }

  @Test
  void ac21CaseJsonWithoutInputs() throws IOException {
    Path caseDir = Files.createDirectories(dir.resolve("c"));
    Files.writeString(caseDir.resolve("case.json"), "{\"id\":\"x\"}");
    assertExit2(caseDir, "the member inputs is missing");
    Files.writeString(caseDir.resolve("case.json"), "{\"inputs\":[]}");
    assertExit2(caseDir, "inputs is not an object");
    Files.writeString(caseDir.resolve("case.json"), "[]");
    assertExit2(caseDir, "case.json is not a JSON object");
    Files.writeString(caseDir.resolve("case.json"), "{");
    assertExit2(caseDir, "case.json is not strict JSON");
  }

  @Test
  void ac21MissingIndexOrMissingRequestMember() throws IOException {
    Path caseDir = Files.createDirectories(dir.resolve("c"));
    Files.writeString(caseDir.resolve("case.json"), "{\"inputs\":{}}");
    assertExit2(caseDir, "the artifact index is missing: artifacts.json");
    Files.writeString(caseDir.resolve("artifacts.json"), "{\"artifacts\":[]}");
    assertExit2(caseDir, "the member /inputs/request is missing");
    Files.writeString(caseDir.resolve("artifacts.json"), "{}");
    assertExit2(caseDir, "the artifact index artifacts.json is invalid");
  }

  @Test
  void ac21InputsArtifactsMustBeAConfinedIndexPath() throws IOException {
    Path caseDir = Files.createDirectories(dir.resolve("c"));
    Files.writeString(caseDir.resolve("case.json"), "{\"inputs\":{\"artifacts\":\"../a.json\"}}");
    assertExit2(caseDir, "/inputs/artifacts must be a relative path");
    Files.writeString(caseDir.resolve("case.json"), "{\"inputs\":{\"artifacts\":7}}");
    assertExit2(caseDir, "/inputs/artifacts is not a string");
  }

  @Test
  void ac21RequestNotInTheIndex() throws IOException {
    SampleCase sample = SampleCase.appendixA(appendix);
    Path caseDir = caseDir(sample.request(appendix.request(appendix.policyRef(), List.of())));
    String other =
        Files.readString(caseDir.resolve("case.json"))
            .replace("requests/case.json", "requests/other.json");
    Files.writeString(caseDir.resolve("case.json"), other);

    assertExit2(caseDir, "/inputs/request https://evaluator.example/requests/other.json");
  }

  @Test
  void ac21RequestFileWithAnotherDigest() throws IOException {
    SampleCase sample = SampleCase.appendixA(appendix);
    Path caseDir = caseDir(sample.request(appendix.request(appendix.policyRef(), List.of())));
    Files.writeString(caseDir.resolve("request.json"), "{}");

    assertExit2(caseDir, "does not match the digest");
  }

  @Test
  void ac21AuthorizedPolicyNotInTheIndex() throws IOException {
    ArtifactRef unknown = Appendix.ref(Appendix.POLICY_ID, new byte[] {9});
    SampleCase sample = SampleCase.appendixA(appendix).authorized(List.of(unknown));

    assertExit2(
        caseDir(sample.request(appendix.request(appendix.policyRef(), List.of()))),
        "/inputs/authorizedTrustPolicies/0");
  }

  @Test
  void ec7DefinitionNotInTheIndex() throws IOException {
    ArtifactRef unknown = Appendix.ref("https://defs.example/unknown", new byte[] {9});
    SampleCase sample = SampleCase.appendixA(appendix).definitions(List.of(unknown));

    assertExit2(
        caseDir(sample.request(appendix.request(appendix.policyRef(), List.of()))),
        "/inputs/supportedDefinitions/0");
  }

  @Test
  void ac21InvalidMembers() throws IOException {
    Path caseDir = Files.createDirectories(dir.resolve("c"));
    Files.writeString(caseDir.resolve("artifacts.json"), "{\"artifacts\":[]}");
    Files.writeString(caseDir.resolve("case.json"), "{\"inputs\":{\"request\":\"x\"}}");
    assertExit2(caseDir, "/inputs/request is not an ArtifactRef");
    Files.writeString(
        caseDir.resolve("case.json"),
        "{\"inputs\":{\"request\":"
            + SampleCase.ref(appendix.policyRef())
            + ",\"supportedDefinitions\":{}}}");
    assertExit2(caseDir, "/inputs/request");
  }

  @Test
  void ac21AnInvalidSupportedSet() throws IOException {
    byte[] notADefinition = "{}".getBytes(StandardCharsets.UTF_8);
    ArtifactRef ref = Appendix.ref("https://defs.example/bad", notADefinition);
    SampleCase sample =
        SampleCase.appendixA(appendix)
            .file("definitions/bad.json", ref, notADefinition)
            .definitions(List.of(ref));

    assertExit2(
        caseDir(sample.request(appendix.request(appendix.policyRef(), List.of()))),
        "/inputs/supportedDefinitions are not a valid supported set");
  }

  @Test
  void ac21NotAnArrayOfReferences() throws IOException {
    SampleCase sample = SampleCase.appendixA(appendix);
    Path caseDir = caseDir(sample.request(appendix.request(appendix.policyRef(), List.of())));
    String text = Files.readString(caseDir.resolve("case.json"));
    Files.writeString(
        caseDir.resolve("case.json"),
        text.replaceFirst("\"supportedDefinitions\":\\[", "\"supportedDefinitions\":7,\"x\":["));

    assertExit2(caseDir, "/inputs/supportedDefinitions is not an array");
  }

  @Test
  void ac21InvalidArguments() throws IOException {
    assertThat(run()).isEqualTo(2);
    assertThat(stderr()).contains("missing command").contains("usage:");
    assertThat(run("verify", "--case", "x", "--out", "y")).isEqualTo(2);
    assertThat(run("info")).isEqualTo(2);
    assertThat(run("info", "--out", "a", "--out", "b")).isEqualTo(2);
    assertThat(run("evaluate", "--out", dir.resolve("o").toString())).isEqualTo(2);
    assertThat(run("--help")).isEqualTo(2);
    assertThat(run("info", "--out", "")).isEqualTo(2);
    assertThat(run("info", "--out", dir.resolve("none/o.json").toString())).isEqualTo(2);
    assertThat(run("info", "--out", dir.toString())).isEqualTo(2);
    assertThat(stderr()).contains("--out is a directory");
    assertThat(
            run(
                "evaluate",
                "--case",
                dir.resolve("none").toString(),
                "--out",
                dir.resolve("o").toString()))
        .isEqualTo(2);
    assertThat(stderr()).contains("the case directory does not exist");
    assertThat(run("evaluate", "--case", "a\0b", "--out", dir.resolve("o").toString()))
        .isEqualTo(2);
    assertThat(stderr()).contains("--case is not a valid path");
  }

  @Test
  void ac21InternalErrorExits3WithoutAResult() throws IOException {
    Path locked = Files.createDirectories(dir.resolve("locked"));
    Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("r-xr-xr-x"));
    try {
      assertThat(run("info", "--out", locked.resolve("o.json").toString())).isEqualTo(3);
      assertThat(stderr()).contains("internal error: java.nio.file.AccessDeniedException");
      assertThat(locked.resolve("o.json")).doesNotExist();
    } finally {
      Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("rwxr-xr-x"));
    }
  }
}
