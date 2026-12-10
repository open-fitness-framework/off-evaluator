package org.openfitnessframework.off.evaluator.server.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.evaluator.policy.StoreInput;
import org.openfitnessframework.off.evaluator.server.Appendix;
import org.openfitnessframework.off.evaluator.server.TestPolicies;
import picocli.CommandLine;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** {@code ova policy validate} and {@code diff} (PROJ-15, AC-3 to AC-11, AC-27, EC-1 to EC-3). */
class PolicyOfflineCommandTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String P = "https://org.example/policies/main";
  private static final String COMPLETENESS =
      "https://defs.example.org/off/attribute-completeness/1.0";
  private static final String CONFORMITY = "https://defs.example.org/off/schema-conformity/1.0";

  @TempDir Path dir;

  private final Map<String, String> env = new HashMap<>();
  private final ByteArrayOutputStream out = new ByteArrayOutputStream();
  private final StringWriter err = new StringWriter();
  private Appendix appendix;

  @BeforeEach
  void setUp() {
    appendix = new Appendix();
    // AC-11: no database or API settings are read; unusable ones change nothing
    env.put("OVA_DATABASE_URL", "jdbc:postgresql://127.0.0.1:1/none");
    env.put(ApiOptions.API_URL, "http://127.0.0.1:1/");
  }

  private int run(String... args) {
    CommandLine line = Ova.commandLine(env, out);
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

  private Path write(String name, byte[] bytes) throws IOException {
    return Files.write(dir.resolve(name), bytes);
  }

  private Path write(String name, String text) throws IOException {
    return write(name, text.getBytes(StandardCharsets.UTF_8));
  }

  private Path definitions(byte[]... files) throws IOException {
    Path folder = Files.createDirectories(dir.resolve("definitions"));
    for (int i = 0; i < files.length; i++) {
      Files.write(folder.resolve("d" + i + ".json"), files[i]);
    }
    return folder;
  }

  // AC-3, AC-4, AC-7
  @Test
  void aValidFileIsNamedWithItsIdVersionAndDigest() throws IOException {
    byte[] bytes = TestPolicies.bytes(P, "4");
    Path file = write("policy.json", bytes);

    assertThat(run("policy", "validate", file.toString())).isZero();

    assertThat(stdout())
        .isEqualTo(
            file
                + ": valid\n  id: "
                + P
                + "\n  version: 4\n  digest: sha-256 "
                + TestPolicies.sha256(bytes)
                + "\n");
    assertThat(err.toString()).isEmpty();
  }

  // AC-4, AC-6, AC-7, AC-27
  @Test
  void invalidFilesListEveryViolationWithThePositionOfASyntaxError() throws IOException {
    Path valid = write("valid.json", TestPolicies.bytes(P, "1"));
    Path syntax = write("syntax.json", "{\n  \"id\": ");
    Path undeclared =
        write("undeclared.json", TestPolicies.bytes(P, "2", ",\"allowNoCredentialStatus\":true"));
    Path unsupported =
        write("unsupported.json", TestPolicies.bytes(P, "3", ",\"requiredExtensions\":[\"E4\"]"));

    int code =
        run(
            "policy",
            "validate",
            "--json",
            valid.toString(),
            syntax.toString(),
            undeclared.toString(),
            unsupported.toString());

    assertThat(code).isEqualTo(1);
    JsonNode results = json();
    assertThat(results.size()).isEqualTo(4);
    assertThat(results.get(0).path("file").asString()).isEqualTo(valid.toString());
    assertThat(results.get(0).path("valid").asBoolean()).isTrue();
    assertThat(results.get(0).path("digest").path("algorithm").asString()).isEqualTo("sha-256");
    assertThat(results.get(0).path("violations").isEmpty()).isTrue();
    assertThat(results.get(0).path("notes").isEmpty()).isTrue();
    JsonNode bad = results.get(1);
    assertThat(bad.path("file").asString()).isEqualTo(syntax.toString());
    assertThat(bad.path("valid").asBoolean()).isFalse();
    assertThat(bad.path("id").isNull()).isTrue();
    assertThat(bad.path("version").isNull()).isTrue();
    assertThat(bad.path("digest").isNull()).isTrue();
    JsonNode position = bad.path("violations").get(0).path("position");
    assertThat(position.path("byteOffset").asLong()).isPositive();
    assertThat(position.path("line").asInt()).isEqualTo(2);
    assertThat(results.get(2).path("violations").findValuesAsString("code"))
        .containsExactly("UNDECLARED_EXTENSION");
    assertThat(results.get(3).path("violations").findValuesAsString("code"))
        .contains("UNSUPPORTED_EXTENSION");
  }

  // AC-4
  @Test
  void theTextOfAnInvalidFileHasPointerCodeAndPosition() throws IOException {
    Path syntax = write("syntax.json", "{\"id\": ");
    Path missing =
        write("missing.json", "{\"specVersion\":\"0.3-draft\",\"type\":\"TrustPolicy\"}");

    assertThat(run("policy", "validate", syntax.toString(), missing.toString())).isEqualTo(1);

    assertThat(stdout())
        .startsWith(syntax + ": invalid\n  /id: JSON_SYNTAX at byte 7 (line 1, column 8)\n")
        .contains(" at byte ")
        .contains("(line 1, column ")
        .contains(missing + ": invalid\n  (document): MISSING_MEMBER\n");
  }

  // EC-1
  @Test
  void theSameFileTwiceIsReportedTwiceInArgumentOrder() throws IOException {
    Path a = write("a.json", TestPolicies.bytes(P, "1"));
    Path b = write("b.json", "[]");

    assertThat(run("policy", "validate", "--json", a.toString(), b.toString(), a.toString()))
        .isEqualTo(1);

    assertThat(json().findValuesAsString("file"))
        .containsExactly(a.toString(), b.toString(), a.toString());
  }

  // AC-3
  @Test
  void aFileOver16MibIsInvalid() throws IOException {
    Path big = write("big.json", new byte[StoreInput.MAX_POLICY_BYTES + 1]);

    assertThat(run("policy", "validate", "--json", big.toString())).isEqualTo(1);

    assertThat(json().get(0).path("violations").get(0).path("code").asString())
        .isEqualTo("POLICY_TOO_LARGE");
  }

  // AC-5, AC-27
  @Test
  void notesEveryAllowedDefinitionTheDefinitionsFolderDoesNotHold() throws IOException {
    Path policy = write("policy.json", appendix.policy);
    Path folder = definitions(appendix.completeness);

    assertThat(run("policy", "validate", "--definitions", folder.toString(), policy.toString()))
        .isZero();

    assertThat(stdout())
        .contains("  notes:\n    " + Appendix.ISSUER + ": DEFINITION_NOT_SUPPORTED definition ")
        .contains(CONFORMITY + " (sha-256 ")
        .doesNotContain(COMPLETENESS);
  }

  // AC-5, AC-6
  @Test
  void theDefinitionsFolderComesFromTheEnvironmentWithoutTheOption() throws IOException {
    Path policy = write("policy.json", appendix.policy);
    env.put("OVA_DEFINITIONS_DIR", definitions(appendix.conformity).toString());

    assertThat(run("policy", "validate", "--json", policy.toString())).isZero();

    JsonNode note = json().get(0).path("notes").get(0);
    assertThat(note.path("issuer").asString()).isEqualTo(Appendix.ISSUER);
    assertThat(note.path("code").asString()).isEqualTo("DEFINITION_NOT_SUPPORTED");
    assertThat(note.path("definition").path("id").asString()).isEqualTo(COMPLETENESS);
    assertThat(json().get(0).path("notes").size()).isEqualTo(1);
  }

  // AC-5, AC-7
  @Test
  void aFolderTheEvaluationWouldRefuseExits2() throws IOException {
    Path policy = write("policy.json", appendix.policy);
    Path folder = definitions("not json".getBytes(StandardCharsets.UTF_8));

    assertThat(run("policy", "validate", "--definitions", folder.toString(), policy.toString()))
        .isEqualTo(2);
    assertThat(err.toString()).startsWith("ova policy validate: --definitions ");
    assertThat(run("policy", "validate", "--definitions", dir.resolve("none").toString(), "x"))
        .isEqualTo(2);
    env.put("OVA_DEFINITIONS_DIR", dir.resolve("none").toString());
    assertThat(run("policy", "validate", policy.toString())).isEqualTo(2);
    assertThat(stdout()).isEmpty();
  }

  // AC-7
  @Test
  void usageErrorsExit2() throws IOException {
    Path valid = write("valid.json", TestPolicies.bytes(P, "1"));

    assertThat(run("policy", "validate")).isEqualTo(2);
    assertThat(run("policy", "validate", valid.toString(), dir.resolve("missing.json").toString()))
        .isEqualTo(2);
    assertThat(run("policy", "validate", dir.toString())).isEqualTo(2);
    assertThat(err.toString()).contains("missing.json: not a readable file");
    assertThat(stdout()).isEmpty();
  }

  // AC-8, AC-27: every change kind
  @Test
  void diffShowsEveryChangeKind() throws IOException {
    String d1 = definition("https://defs.example/d1", "");
    String key = "{\"id\":\"https://a.example/issuer#k1\",\"algorithm\":\"ES256\",\"key\":";
    String jwk = jwkOf(TestPolicies.json(P, "1", ""));
    Path old =
        write(
            "old.json",
            policy(
                "1",
                "[{\"issuer\":\"https://a.example/issuer\",\"keys\":["
                    + key
                    + jwk
                    + "}],\"allowedDefinitions\":["
                    + d1
                    + "]},"
                    + issuer("https://b.example/issuer", key, jwk, d1)
                    + "]",
                ",\"maxAssessmentAgeSeconds\":60"));
    Path updated =
        write(
            "new.json",
            policy(
                "2",
                "[{\"issuer\":\"https://a.example/issuer\",\"keys\":["
                    + key
                    + jwk
                    + "}],\"allowedDefinitions\":["
                    + definition("https://defs.example/d1", "v2")
                    + "]},"
                    + issuer("https://c.example/issuer", key, jwk, d1)
                    + "]",
                ",\"maxAssessmentAgeSeconds\":120"));

    assertThat(run("policy", "diff", old.toString(), updated.toString()))
        .as(err::toString)
        .isZero();

    assertThat(stdout())
        .contains("From: " + P + " (sha-256 ")
        .contains("Same policy: yes\n")
        .contains("Digests equal: no\n")
        .contains("Changes:\n")
        .contains("  changed version: \"1\" -> \"2\"\n")
        .contains("  removed trustedIssuers[\"https://b.example/issuer\"]: {")
        .contains("  added trustedIssuers[\"https://c.example/issuer\"]: {")
        .contains(
            "  digest-changed trustedIssuers[\"https://a.example/issuer\"]"
                + ".allowedDefinitions[\"https://defs.example/d1\"]: {")
        .contains("  changed maxAssessmentAgeSeconds: 60 -> 120\n");

    out.reset();
    assertThat(run("policy", "diff", "--json", old.toString(), updated.toString())).isZero();
    JsonNode diff = json();
    assertThat(diff.path("changes").findValuesAsString("kind"))
        .contains("added", "removed", "changed", "digest-changed");
    assertThat(diff.path("samePolicy").asBoolean()).isTrue();
    assertThat(diff.path("noChangeInContent").asBoolean()).isFalse();
    assertThat(diff.path("from").path("digest").path("value").asString()).hasSize(64);
  }

  // AC-8, a setting that is not set on one side
  @Test
  void diffShowsASettingThatIsNotSet() throws IOException {
    Path old = write("old.json", TestPolicies.bytes(P, "1"));
    Path updated = write("new.json", TestPolicies.bytes(P, "1", ",\"maxAssessmentAgeSeconds\":60"));

    assertThat(run("policy", "diff", old.toString(), updated.toString())).isZero();

    assertThat(stdout()).contains("  changed maxAssessmentAgeSeconds: not set -> 60\n");
  }

  @Test
  void aValueByTheSpecificationsDefaultIsMarked() {
    JsonNode diff =
        JSON.readTree(
            "{\"from\":{},\"to\":{},\"changes\":[{\"kind\":\"changed\",\"location\":\"x\","
                + "\"oldValue\":{\"source\":\"specification-default\",\"value\":[\"a\"]},"
                + "\"newValue\":{\"source\":\"stated\",\"value\":[\"b\"]}}]}");

    assertThat(PolicyTexts.diff(diff, ""))
        .contains("  changed x: [\"a\"] (specification default) -> [\"b\"]\n");
  }

  // EC-3, AC-27: no change
  @Test
  void aFileWithItselfHasNoChangeInContent() throws IOException {
    Path file = write("policy.json", TestPolicies.bytes(P, "1"));

    assertThat(run("policy", "diff", file.toString(), file.toString())).isZero();

    assertThat(stdout()).contains("Digests equal: yes\n").endsWith("No change in content\n");
    out.reset();
    assertThat(run("policy", "diff", "--json", file.toString(), file.toString())).isZero();
    assertThat(json().path("noChangeInContent").asBoolean()).isTrue();
    assertThat(json().path("digestsEqual").asBoolean()).isTrue();
    assertThat(json().path("changes").isEmpty()).isTrue();
  }

  // EC-2
  @Test
  void twoDifferentPoliciesAreComparedAndMarked() throws IOException {
    Path a = write("a.json", TestPolicies.bytes(P, "1"));
    Path b = write("b.json", TestPolicies.bytes("https://org.example/policies/other", "1"));

    assertThat(run("policy", "diff", a.toString(), b.toString())).isZero();

    assertThat(stdout()).contains("Same policy: no, different policies\n");
  }

  // AC-10
  @Test
  void anInvalidSideShowsItsViolationsAndExits1() throws IOException {
    Path valid = write("valid.json", TestPolicies.bytes(P, "1"));
    Path invalid = write("invalid.json", "{\"id\":");
    Path big = write("big.json", new byte[StoreInput.MAX_POLICY_BYTES + 1]);

    assertThat(run("policy", "diff", invalid.toString(), big.toString())).isEqualTo(1);

    assertThat(stdout()).isEmpty();
    assertThat(err.toString())
        .contains(
            "ova policy diff: "
                + invalid
                + ": not a valid trust policy\n  /id: JSON_SYNTAX at byte 6")
        .contains("ova policy diff: " + big + ": not a valid trust policy\n")
        .contains("POLICY_TOO_LARGE");
    assertThat(run("policy", "diff", valid.toString())).isEqualTo(2);
    assertThat(run("policy", "diff", valid.toString(), dir.resolve("none").toString()))
        .isEqualTo(2);
  }

  // AC-10: anything but exactly two files is a usage error, no file is read
  @Test
  void diffTakesExactlyTwoFiles() throws IOException {
    Path a = write("a.json", TestPolicies.bytes(P, "1"));
    Path b = write("b.json", TestPolicies.bytes(P, "2"));
    String missing = dir.resolve("none").toString();
    String[][] wrong = {
      {},
      {a.toString()},
      {a.toString(), a.toString(), b.toString()},
      {a.toString(), a.toString(), b.toString(), b.toString()},
      {a.toString(), a.toString(), missing, missing},
    };
    for (String[] files : wrong) {
      err.getBuffer().setLength(0);
      String[] args = new String[files.length + 2];
      args[0] = "policy";
      args[1] = "diff";
      System.arraycopy(files, 0, args, 2, files.length);
      assertThat(run(args)).as("%d files", files.length).isEqualTo(2);
      assertThat(stdout()).isEmpty();
      assertThat(err.toString())
          .contains(
              "ova policy diff: give exactly two files, the old and the new policy ("
                  + files.length
                  + " given)");
    }

    StringWriter help = new StringWriter();
    CommandLine line = Ova.commandLine(env, out);
    line.setOut(new PrintWriter(help, true));
    assertThat(line.execute("policy", "diff", "--help")).isZero();
    assertThat(help.toString())
        .contains("ova policy diff [-hV] [--json] <old> <new>")
        .doesNotContain("...")
        .doesNotContain("[<old>]");
  }

  // AC-1, AC-2
  @Test
  void theHelpListsOptionsExitCodesAndAnExample() {
    for (String command : new String[] {"validate", "diff", "draft", "publish"}) {
      StringWriter help = new StringWriter();
      CommandLine line = Ova.commandLine(env, out);
      line.setOut(new PrintWriter(help, true));
      assertThat(line.execute("policy", command, "--help")).isZero();
      assertThat(help.toString())
          .as(command)
          .contains("Exit codes:")
          .contains("Example:")
          .contains("ova policy " + command);
    }
    StringWriter help = new StringWriter();
    CommandLine line = Ova.commandLine(env, out);
    line.setOut(new PrintWriter(help, true));
    assertThat(line.execute("--help")).isZero();
    assertThat(help.toString())
        .contains("policy")
        .contains("3   ova policy draft and publish: the OVA could not be reached.");
  }

  @Test
  void policyWithoutACommandShowsItsUsageAndExits2() {
    assertThat(run("policy")).isEqualTo(2);
    assertThat(err.toString()).contains("validate").contains("publish");
  }

  private static String definition(String id, String salt) {
    return "{\"id\":\""
        + id
        + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
        + TestPolicies.sha256(id + salt)
        + "\"}}";
  }

  private static String issuer(String issuer, String key, String jwk, String definition) {
    return "{\"issuer\":\""
        + issuer
        + "\",\"keys\":["
        + key.replace("https://a.example/issuer", issuer)
        + jwk
        + "}],\"allowedDefinitions\":["
        + definition
        + "]}";
  }

  private static String policy(String version, String issuers, String extra) {
    return "{\"specVersion\":\"0.3-draft\",\"type\":\"TrustPolicy\",\"id\":\""
        + P
        + "\",\"version\":\""
        + version
        + "\",\"trustedIssuers\":"
        + issuers
        + extra
        + "}";
  }

  /** The public JWK of {@link TestPolicies}, generated at test time. */
  private static String jwkOf(String policy) {
    JsonNode key = JSON.readTree(policy).path("trustedIssuers").get(0).path("keys").get(0);
    return JSON.writeValueAsString(key.path("key"));
  }
}
