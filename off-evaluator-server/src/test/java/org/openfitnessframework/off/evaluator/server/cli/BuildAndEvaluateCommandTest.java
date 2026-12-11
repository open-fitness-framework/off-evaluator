package org.openfitnessframework.off.evaluator.server.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetAddress;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.jose.SoftwareSigner;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.evaluator.build.RequestBuilder;
import org.openfitnessframework.off.evaluator.fetch.HostResolver;
import org.openfitnessframework.off.evaluator.server.Appendix;
import org.openfitnessframework.off.evaluator.server.JsonStubs;
import org.openfitnessframework.off.evaluator.server.StubOfc;
import org.openfitnessframework.off.evaluator.server.config.FetchConfiguration;
import org.openfitnessframework.off.evaluator.server.config.ResolveConfiguration;
import picocli.CommandLine;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** {@code ova build-and-evaluate} (PROJ-11, AC-27 to AC-32) against an in-process stub OFC. */
class BuildAndEvaluateCommandTest {

  private static final Instant NOW = Instant.parse("2026-11-28T12:00:05.600Z");
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final UUID UUID_1 = UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e");
  private static final HostResolver LOOPBACK = host -> List.of(InetAddress.getLoopbackAddress());
  private static final String PURPOSE = "https://purposes.example.org/3d-city-model";
  private static final String VALID_FROM = "2026-11-02T10:00:00Z";

  private static Appendix appendix;

  @TempDir Path dir;

  private StubOfc ofc;
  private Path definitions;
  private Path policy;
  private final Map<String, String> env = new HashMap<>();
  private final ByteArrayOutputStream out = new ByteArrayOutputStream();
  private final StringWriter err = new StringWriter();

  @BeforeAll
  static void keys() {
    appendix = new Appendix();
  }

  @BeforeEach
  void start() throws IOException {
    ofc = new StubOfc();
    ofc.put(appendix.profile);
    definitions = Files.createDirectory(dir.resolve("definitions"));
    Files.write(definitions.resolve("completeness.json"), appendix.completeness);
    Files.write(definitions.resolve("conformity.json"), appendix.conformity);
    policy = Files.write(dir.resolve("policy.json"), appendix.policy);
    env.put(FetchConfiguration.ALLOWED_HOSTS, "ofc.test");
  }

  @AfterEach
  void stop() {
    ofc.close();
  }

  private int run(String... args) {
    CommandLine line =
        new CommandLine(
            new BuildAndEvaluateCommand(
                env, Clock.fixed(NOW, ZoneOffset.UTC), () -> UUID_1, out, LOOPBACK));
    line.setErr(new PrintWriter(err, true));
    line.setOut(new PrintWriter(err, true));
    return line.execute(args);
  }

  private String stdout() {
    return out.toString(StandardCharsets.UTF_8);
  }

  private static String subject() {
    return "{\"assetId\":\"https://data.city.example/buildings\","
        + "\"representationId\":\"https://data.city.example/buildings/geopackage\","
        + "\"snapshotId\":\"https://data.city.example/buildings/snapshots/2026-11-01\","
        + "\"digestKind\":\"content\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":"
        + "\"94cb6a728b545adccb461ebb4f34088002a6dd57160f4e8203c07e1f11ad0df6\"}}";
  }

  private static String pinnedProfile() {
    ArtifactRef ref = appendix.profileRef();
    return "\"profile\":{\"id\":\""
        + ref.id()
        + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
        + ref.digest().value()
        + "\"}}";
  }

  private Path input(String... members) throws IOException {
    String json =
        "{\"subject\":"
            + subject()
            + ","
            + String.join(",", members)
            + ",\"evaluatedAt\":\"2026-11-28T12:00:00Z\""
            + ",\"id\":\"https://city.example/evaluations/built-1\"}";
    return Files.writeString(dir.resolve("build.json"), json);
  }

  private List<String> args(Path input, String... more) {
    List<String> args = new ArrayList<>();
    args.addAll(
        List.of(
            "--input",
            input.toString(),
            "--policy",
            policy.toString(),
            "--ofc",
            ofc.base(),
            "--definitions",
            definitions.toString()));
    args.addAll(List.of(more));
    return args;
  }

  private int run(List<String> args) {
    return run(args.toArray(String[]::new));
  }

  private void listProfile() {
    ofc.profiles.add(
        new StubOfc.Profile(
            appendix.profileRef().id(), "1.0.0", appendix.profileRef().digest().value()));
  }

  // --- AC-27 to AC-30 --------------------------------------------------------------------------

  @Test
  void ac30AFitBuildByPurposeAsJson() throws IOException {
    listProfile();
    byte[] report = appendix.report("https://validator.example/reports/c1");
    String hex = ofc.listReport(report, VALID_FROM, null);

    int code =
        run(
            args(
                input("\"purpose\":\"" + PURPOSE + "\""),
                "--json",
                "--decided-at",
                "2026-11-28T12:00:05Z",
                "--fail-unless-fit"));

    assertThat(code).as(err.toString()).isZero();
    JsonNode answer = JSON.readTree(out.toByteArray());
    assertThat(answer.propertyNames()).containsExactly("decision", "request", "record");
    assertThat(answer.path("decision").path("result").asString()).isEqualTo("FIT");
    assertThat(answer.path("decision").path("decidedAt").asString())
        .isEqualTo("2026-11-28T12:00:05Z");
    assertThat(answer.path("decision").path("limitations").get(0).asString())
        .startsWith("Evidence set discovered by the evaluator");
    assertThat(answer.path("request").path("trustPolicy").path("digest").path("value").asString())
        .isEqualTo(Appendix.sha(appendix.policy).value());
    assertThat(answer.path("request").path("reportResources").get(0).path("id").asString())
        .isEqualTo(ofc.base() + "artifacts/sha256/" + hex);
    assertThat(answer.path("record").path("discovery").path("reports").path("pinned").asInt())
        .isEqualTo(1);
    assertThat(err.toString()).isEmpty();
  }

  @Test
  void ac30ATextSummaryWithTheDiscoveryLineAndFailUnlessFit() throws IOException {
    int code = run(args(input(pinnedProfile()), "--fail-unless-fit"));

    assertThat(code).as(err.toString()).isEqualTo(EvaluateCommand.NOT_FIT);
    assertThat(stdout()).contains("Discovery: 0 reports listed, 0 pinned (0 withdrawn)", "1 page");
  }

  @Test
  void ac28TheOfcComesFromTheEnvironmentWithoutOfc() throws IOException {
    env.put(ResolveConfiguration.OFC_BASE_URL, ofc.base());
    List<String> args =
        List.of(
            "--input",
            input(pinnedProfile()).toString(),
            "--policy",
            policy.toString(),
            "--definitions",
            definitions.toString());

    assertThat(run(args)).as(err.toString()).isZero();
    assertThat(stdout()).contains("Discovery:");
  }

  // --- AC-27 to AC-29: usage ---------------------------------------------------------------------

  @Test
  void ac27UsageErrorsExitTwo() throws IOException {
    Path input = input(pinnedProfile());
    // no --policy
    assertThat(run("--input", input.toString(), "--ofc", ofc.base())).isEqualTo(Ova.INVALID);
    // two policies
    assertThat(
            run(
                "--input",
                input.toString(),
                "--policy",
                policy.toString(),
                "--policy",
                policy.toString(),
                "--ofc",
                ofc.base()))
        .isEqualTo(Ova.INVALID);
    assertThat(err.toString()).contains("exactly one --policy");
    // trustPolicy in the input
    Path withPolicy =
        Files.writeString(
            dir.resolve("with-policy.json"),
            "{\"subject\":"
                + subject()
                + ","
                + pinnedProfile()
                + ",\"trustPolicy\":{\"id\":\""
                + Appendix.POLICY_ID
                + "\"}}");
    assertThat(run(args(withPolicy))).isEqualTo(Ova.INVALID);
    // not an object
    Path array = Files.writeString(dir.resolve("array.json"), "[]");
    assertThat(run(args(array))).isEqualTo(Ova.INVALID);
    // a missing file
    assertThat(run(args(dir.resolve("missing.json")))).isEqualTo(Ova.INVALID);
    // a bad --decided-at
    assertThat(run(args(input, "--decided-at", "now"))).isEqualTo(Ova.INVALID);
    assertThat(ofc.targets).isEmpty();
  }

  @Test
  void ac28NoOfcExitsTwo() throws IOException {
    List<String> args =
        List.of("--input", input(pinnedProfile()).toString(), "--policy", policy.toString());

    assertThat(run(args)).isEqualTo(Ova.INVALID);
    assertThat(err.toString()).contains("--ofc");
  }

  @Test
  void ac29APolicyFileThatIsNotATrustPolicyExitsTwo() throws IOException {
    policy = Files.writeString(dir.resolve("bad-policy.json"), "{\"type\":\"x\"}");

    assertThat(run(args(input(pinnedProfile())))).isEqualTo(Ova.INVALID);
    assertThat(err.toString()).contains("not a trust policy").doesNotContain("\"type\"");
  }

  // --- AC-31: refusals and the OFC ---------------------------------------------------------------

  @Test
  void ac31RefusalsExitOneWithTheCodeAndEveryLine() throws IOException {
    Path invalid =
        Files.writeString(
            dir.resolve("invalid.json"),
            "{\"subject\":" + subject() + "," + pinnedProfile() + ",\"x\":1}");
    assertThat(run(args(invalid))).isEqualTo(BuildAndEvaluateCommand.REFUSED);
    assertThat(err.toString()).contains("BUILD_INVALID", "/x: UNKNOWN_MEMBER");

    assertThat(run(args(input("\"purpose\":\"" + PURPOSE + "\""))))
        .isEqualTo(BuildAndEvaluateCommand.REFUSED);
    assertThat(err.toString()).contains("PROFILE_NOT_FOUND", "lists no profile");

    listProfile();
    ofc.profiles.add(new StubOfc.Profile("https://profiles.example.org/b", "2", "b".repeat(64)));
    assertThat(run(args(input("\"purpose\":\"" + PURPOSE + "\""))))
        .isEqualTo(BuildAndEvaluateCommand.REFUSED);
    assertThat(err.toString()).contains("PROFILE_AMBIGUOUS", "https://profiles.example.org/b");

    String missing =
        "\"profile\":{\"id\":\"https://profiles.example.org/missing.json\","
            + "\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
            + "0".repeat(64)
            + "\"}}";
    assertThat(run(args(input(missing)))).isEqualTo(BuildAndEvaluateCommand.REFUSED);
    assertThat(err.toString()).contains("PROFILE_NOT_FOUND");

    Path future =
        Files.writeString(
            dir.resolve("future.json"),
            "{\"subject\":"
                + subject()
                + ","
                + pinnedProfile()
                + ",\"evaluatedAt\":\"2027-01-01T00:00:00Z\"}");
    assertThat(run(args(future))).isEqualTo(BuildAndEvaluateCommand.REFUSED);
    assertThat(err.toString()).contains("EVALUATED_AT_IN_FUTURE");

    assertThat(run(args(input(pinnedProfile()), "--decided-at", "2026-11-01T00:00:00Z")))
        .isEqualTo(BuildAndEvaluateCommand.REFUSED);
    assertThat(err.toString()).contains("DECIDED_AT_BEFORE_EVALUATED_AT");
  }

  @Test
  void ac31AnOfcThatFailsExitsThree() throws IOException {
    ofc.override("/ofc/v1/reports", StubOfc.Canned.of(503, "{}"));

    assertThat(run(args(input(pinnedProfile())))).isEqualTo(BuildAndEvaluateCommand.UNREACHABLE);
    assertThat(err.toString()).contains("OFC_UNAVAILABLE");
    assertThat(stdout()).isEmpty();
  }

  // --- PROJ-12, AC-19, AC-20: open trust ---------------------------------------------------------

  private List<String> openArgs(Path input, String... more) {
    List<String> args = new ArrayList<>(args(input, more));
    int at = args.indexOf("--policy");
    args.remove(at + 1);
    args.remove(at);
    args.add("--open-trust");
    return args;
  }

  /** Serves a JWKS over TLS for one issuer and lists a report it signed; returns the issuer. */
  private static String serveIssuer(JsonStubs.Stub tls, StubOfc ofc, String name) throws Exception {
    String issuer = "https://" + JsonStubs.HOST + ":" + tls.port() + "/issuers/" + name;
    String kid = "https://" + JsonStubs.HOST + "/issuers/" + name + "#key-1";
    ECKey key =
        new ECKeyGenerator(Curve.P_256)
            .keyID(kid)
            .algorithm(JWSAlgorithm.ES256)
            .keyUse(KeyUse.SIGNATURE)
            .generate();
    tls.serve("/issuers/" + name, "{\"keys\":[" + key.toPublicJWK().toJSONString() + "]}");
    SoftwareSigner signer = SoftwareSigner.fromPkcs8(key.toECPrivateKey().getEncoded());
    ofc.listReport(
        Appendix.report("https://validator.example/reports/" + name, issuer, kid, signer),
        VALID_FROM,
        null,
        issuer);
    return issuer;
  }

  @Test
  void openTrustUsageErrorsExitTwoBeforeAnythingIsFetched() throws IOException {
    Path input = input(pinnedProfile());
    Path file = dir.resolve("generated.json");

    // --open-trust and --policy together
    List<String> both =
        new ArrayList<>(args(input, "--open-trust", "--policy-out", file.toString()));
    assertThat(run(both)).isEqualTo(2);
    // --open-trust without --policy-out
    assertThat(run(openArgs(input))).isEqualTo(2);
    assertThat(err.toString()).contains("--policy-out");
    // --policy-out without --open-trust
    assertThat(run(args(input, "--policy-out", file.toString()))).isEqualTo(2);
    // a path that cannot be written
    Path nowhere = dir.resolve("missing").resolve("generated.json");
    assertThat(run(openArgs(input, "--policy-out", nowhere.toString()))).isEqualTo(2);
    // trust in the input belongs to the API only
    assertThat(
            run(
                openArgs(
                    input(pinnedProfile(), "\"trust\":\"open\""), "--policy-out", file.toString())))
        .isEqualTo(2);
    assertThat(ofc.targets).isEmpty();
    assertThat(file).doesNotExist();
    assertThat(stdout()).isEmpty();
  }

  @Test
  void openTrustWritesThePolicyAndTheSavedRequestReRunsWithIt() throws Exception {
    Path tlsDir = Files.createDirectory(dir.resolve("tls"));
    Path caFile = tlsDir.resolve("ca.pem");
    try (JsonStubs.Stub tls = new JsonStubs.Stub(JsonStubs.httpsServer(caFile))) {
      env.put(FetchConfiguration.ALLOWED_HOSTS, "ofc.test," + JsonStubs.HOST);
      env.put(FetchConfiguration.CA_FILE, caFile.toString());
      String issuer = serveIssuer(tls, ofc, "cli");
      Path file = Files.writeString(dir.resolve("generated.json"), "old content");

      int code =
          run(
              openArgs(
                  input(pinnedProfile()),
                  "--policy-out",
                  file.toString(),
                  "--json",
                  "--decided-at",
                  "2026-11-28T12:00:05Z"));

      assertThat(code).as(err.toString()).isZero();
      JsonNode answer = JSON.readTree(out.toByteArray());
      JsonNode decision = answer.path("decision");
      assertThat(decision.path("result").asString()).isEqualTo("FIT");
      assertThat(decision.path("limitations").get(0).asString())
          .endsWith(RequestBuilder.OPEN_TRUST_SENTENCE);
      JsonNode pinned = answer.path("request").path("trustPolicy");
      assertThat(pinned.path("id").asString()).isEqualTo("urn:ova:open-trust");
      // AC-20: the file holds exactly the pinned bytes, replacing what was there
      byte[] written = Files.readAllBytes(file);
      assertThat(Appendix.sha(written).value())
          .isEqualTo(pinned.path("digest").path("value").asString());
      JsonNode openTrust = answer.path("record").path("openTrust");
      assertThat(openTrust.path("policy").asString()).isEqualTo("generated");
      assertThat(openTrust.path("issuers").get(0).path("issuer").asString()).isEqualTo(issuer);
      assertThat(openTrust.path("issuers").get(0).path("keys").asInt()).isEqualTo(1);
      assertThat(answer.path("record").path("trustPolicy").has("kind")).isFalse();
      assertThat(err.toString()).isEmpty();

      // AC-20: ova evaluate --request <saved request> --policy <file>
      Path request =
          Files.write(dir.resolve("request.json"), JSON.writeValueAsBytes(answer.path("request")));
      String reportHex = ofc.reports.getFirst().digest();
      Path report = dir.resolve("report.jws");
      Files.write(report, ofc.artifact(reportHex));
      Path profile = Files.write(dir.resolve("profile.json"), appendix.profile);
      ByteArrayOutputStream again = new ByteArrayOutputStream();
      Map<String, String> offline =
          Map.of(
              "OVA_DEFINITIONS_DIR", definitions.toString(),
              "OVA_EVALUATOR_ID", "https://ova.test/ova",
              "OVA_VERSION", "9.9.9");
      CommandLine evaluate =
          new CommandLine(
              new EvaluateCommand(offline, Clock.fixed(NOW, ZoneOffset.UTC), () -> UUID_1, again));
      StringWriter evaluateErr = new StringWriter();
      evaluate.setErr(new PrintWriter(evaluateErr, true));
      int rerun =
          evaluate.execute(
              "--json",
              "--request",
              request.toString(),
              "--policy",
              file.toString(),
              "--file",
              report.toString(),
              "--file",
              profile.toString(),
              "--decided-at",
              "2026-11-28T12:00:05Z");
      assertThat(rerun).as(evaluateErr.toString()).isZero();
      JsonNode second = JSON.readTree(again.toByteArray()).path("decision");
      assertThat(second.path("result").asString()).isEqualTo("FIT");
      List<String> built = new ArrayList<>();
      decision.path("limitations").forEach(l -> built.add(l.asString()));
      List<String> offlineLimits = new ArrayList<>();
      second.path("limitations").forEach(l -> offlineLimits.add(l.asString()));
      assertThat(offlineLimits.subList(1, offlineLimits.size()))
          .isEqualTo(built.subList(1, built.size()));
    }
  }

  @Test
  void openTrustWithoutAnIssuerLeftExitsOneWithEveryIssuerAndItsCode() throws Exception {
    Path tlsDir = Files.createDirectory(dir.resolve("tls"));
    Path caFile = tlsDir.resolve("ca.pem");
    try (JsonStubs.Stub tls = new JsonStubs.Stub(JsonStubs.httpsServer(caFile))) {
      env.put(FetchConfiguration.ALLOWED_HOSTS, "ofc.test," + JsonStubs.HOST);
      env.put(FetchConfiguration.CA_FILE, caFile.toString());
      String issuer = serveIssuer(tls, ofc, "gone");
      tls.serve("/issuers/gone", "{\"keys\":[]}");
      Path file = dir.resolve("generated.json");

      int code = run(openArgs(input(pinnedProfile()), "--policy-out", file.toString()));

      assertThat(code).isEqualTo(1);
      assertThat(err.toString())
          .contains("OPEN_TRUST_NO_ISSUER")
          .contains(issuer)
          .contains("NO_USABLE_KEY");
      assertThat(file).doesNotExist();
      assertThat(stdout()).isEmpty();
    }
  }

  @Test
  void openTrustTextSummaryNamesTheIssuersAndTheFile() throws Exception {
    Path tlsDir = Files.createDirectory(dir.resolve("tls"));
    Path caFile = tlsDir.resolve("ca.pem");
    try (JsonStubs.Stub tls = new JsonStubs.Stub(JsonStubs.httpsServer(caFile))) {
      env.put(FetchConfiguration.ALLOWED_HOSTS, "ofc.test," + JsonStubs.HOST);
      env.put(FetchConfiguration.CA_FILE, caFile.toString());
      serveIssuer(tls, ofc, "text");
      Path file = dir.resolve("generated.json");

      int code =
          run(
              openArgs(
                  input(pinnedProfile()),
                  "--policy-out",
                  file.toString(),
                  "--decided-at",
                  "2026-11-28T12:00:05Z"));

      assertThat(code).as(err.toString()).isZero();
      assertThat(stdout())
          .contains("Open trust: 1 of 1 issuers trusted, 0 keys left out; policy written to");
      assertThat(file).exists();
    }
  }

  // --- AC-32: help -------------------------------------------------------------------------------

  @Test
  void ac32HelpListsOptionsExitCodesAndAnExample() {
    StringWriter help = new StringWriter();
    CommandLine line = Ova.commandLine(Map.of());
    line.setOut(new PrintWriter(help, true));
    assertThat(line.execute("build-and-evaluate", "--help")).isZero();
    assertThat(help.toString())
        .contains("--input=<file>")
        .contains("--policy=<file>")
        .contains("--open-trust")
        .contains("--policy-out=<file>")
        .contains("--ofc=<url>")
        .contains("--definitions=<dir>")
        .contains("--decided-at=<time>")
        .contains("--json")
        .contains("--fail-unless-fit")
        .contains("Exit codes:")
        .contains("  3   The OFF Catalogue could not be reached")
        .contains("Example:")
        .contains("ova build-and-evaluate --input build.json");

    StringWriter top = new StringWriter();
    CommandLine ova = Ova.commandLine(Map.of());
    ova.setOut(new PrintWriter(top, true));
    assertThat(ova.execute("--help")).isZero();
    assertThat(top.toString())
        .contains("build-and-evaluate")
        .contains("3   A service (the OVA or the OFC) could not be reached.");
  }
}
