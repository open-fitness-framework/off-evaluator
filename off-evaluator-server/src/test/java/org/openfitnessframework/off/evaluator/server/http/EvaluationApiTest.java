package org.openfitnessframework.off.evaluator.server.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.openfitnessframework.off.evaluator.server.TestGateway.claims;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.javalin.Javalin;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.Evaluator;
import org.openfitnessframework.off.evaluator.db.DatabaseMigrator;
import org.openfitnessframework.off.evaluator.definition.DefinitionFolder;
import org.openfitnessframework.off.evaluator.definition.SupportedSet;
import org.openfitnessframework.off.evaluator.evaluate.ByteBudget;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationService;
import org.openfitnessframework.off.evaluator.evaluate.StorePolicyAuthority;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;
import org.openfitnessframework.off.evaluator.fetch.Fetcher;
import org.openfitnessframework.off.evaluator.fetch.HostResolver;
import org.openfitnessframework.off.evaluator.policy.PolicyStore;
import org.openfitnessframework.off.evaluator.resolve.Resolver;
import org.openfitnessframework.off.evaluator.resolve.ResolverSettings;
import org.openfitnessframework.off.evaluator.resolve.StoreTrustPolicies;
import org.openfitnessframework.off.evaluator.server.Appendix;
import org.openfitnessframework.off.evaluator.server.LogCapture;
import org.openfitnessframework.off.evaluator.server.MutableClock;
import org.openfitnessframework.off.evaluator.server.TestDatabase;
import org.openfitnessframework.off.evaluator.server.TestGateway;
import org.openfitnessframework.off.evaluator.server.cli.Ova;
import org.openfitnessframework.off.evaluator.server.gateway.GatewayKeys;
import org.openfitnessframework.off.evaluator.server.gateway.GatewaySettings;
import org.openfitnessframework.off.evaluator.server.gateway.TokenVerifier;
import org.openfitnessframework.off.evaluator.server.logging.JsonLineEncoder;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** PROJ-7 over HTTP, every answer validated against {@code openapi.yaml}. */
class EvaluationApiTest {

  private static final Instant NOW = Instant.parse("2026-11-28T12:00:05Z");
  private static final String EVALUATIONS = "/v1/evaluations";
  private static final String SUPPORTED = "/v1/definitions/supported";
  private static final String POLICIES = "/v1/policies";
  private static final String BOUNDARY = "----ova-test-boundary";
  private static final long MAX_BODY = 200_000;

  @TempDir static Path folder;

  private static EmbeddedPostgres postgres;
  private static TestGateway gateway;
  private static Javalin app;
  private static ApiHarness api;
  private static Appendix appendix;
  private static ByteBudget budget;

  @BeforeAll
  static void start() throws Exception {
    postgres = EmbeddedPostgres.start();
    new DatabaseMigrator().migrate(TestDatabase.settings(postgres));
    gateway = new TestGateway();
    appendix = new Appendix();
    Files.write(folder.resolve("completeness.json"), appendix.completeness);
    Files.write(folder.resolve("conformity.json"), appendix.conformity);
    SupportedSet definitions = DefinitionFolder.read(folder);
    MutableClock clock = new MutableClock(NOW);
    PolicyStore store = new PolicyStore(postgres.getPostgresDatabase(), clock, UUID::randomUUID);
    Resolver resolver =
        new Resolver(
            ResolverSettings.offline(),
            FetchRules.of(List.of(), List.of()),
            HostResolver.SYSTEM,
            new StoreTrustPolicies(store),
            clock);
    EvaluationService service =
        new EvaluationService(
            resolver,
            new StorePolicyAuthority(store),
            definitions,
            new Evaluator("https://ova.test/ova", "9.9.9"),
            Clock.fixed(NOW, ZoneOffset.UTC),
            UUID::randomUUID);
    budget = new ByteBudget(300_000, Duration.ofMillis(300));
    GatewaySettings settings = SignedInApiTest.settings(gateway);
    GatewayKeys keys =
        new GatewayKeys(
            settings.jwksUrl(),
            settings.jwksMaxAge(),
            new Fetcher(FetchRules.of(List.of("127.0.0.1"), List.of())),
            clock);
    app =
        OvaServer.create(
                0,
                () -> true,
                OpenApiDocument.loadAsJson(),
                new SignedInApi(
                    new TokenVerifier(settings, keys, clock),
                    store,
                    ProblemCatalogue.load(),
                    new EvaluationApi(service, budget, MAX_BODY)))
            .start();
    api = new ApiHarness(app);
  }

  @AfterAll
  static void stop() throws IOException {
    app.stop();
    gateway.close();
    postgres.close();
  }

  private static String org() {
    return "org-" + UUID.randomUUID();
  }

  private static String token(String org, @Nullable Object roles) {
    return gateway.es256(claims(NOW, "alice", org, roles));
  }

  private static String evaluator(String org) {
    return token(org, List.of("ova:evaluate"));
  }

  private static void publish(String org, byte[] policy) {
    ApiHarness.Answer answer =
        api.post(
            POLICIES,
            POLICIES,
            token(org, List.of("ova:policy-admin")),
            "application/json",
            policy);
    assertThat(answer.status()).isEqualTo(201);
  }

  /** A multipart body; each part is {name, bytes}. */
  private static byte[] multipart(Object... nameAndBytes) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.writeBytes(ascii("preamble\r\n"));
    for (int i = 0; i < nameAndBytes.length; i += 2) {
      out.writeBytes(
          ascii(
              "--"
                  + BOUNDARY
                  + "\r\nContent-Disposition: form-data; name=\""
                  + nameAndBytes[i]
                  + "\"; filename=\"f"
                  + i
                  + ".json\"\r\nContent-Type: application/octet-stream\r\n\r\n"));
      out.writeBytes((byte[]) nameAndBytes[i + 1]);
      out.writeBytes(ascii("\r\n"));
    }
    out.writeBytes(ascii("--" + BOUNDARY + "--\r\nepilogue"));
    return out.toByteArray();
  }

  private static byte[] ascii(String text) {
    return text.getBytes(StandardCharsets.US_ASCII);
  }

  private static ApiHarness.Answer postMultipart(String token, String query, byte[] body) {
    return api.post(
        EVALUATIONS,
        EVALUATIONS + query,
        token,
        "multipart/form-data; boundary=\"" + BOUNDARY + "\"",
        body);
  }

  // --- listing ---------------------------------------------------------------------------------

  @Test
  void ac8ToAc10TheListingIsPublicSortedAndCached() {
    ApiHarness.Answer answer = api.get(SUPPORTED, SUPPORTED, null);

    assertThat(answer.status()).isEqualTo(200);
    assertThat(answer.header("Cache-Control")).isEqualTo("public, max-age=300");
    JsonNode list = answer.json().path("definitions");
    assertThat(list).hasSize(2);
    assertThat(list.get(0).path("id").asString())
        .isEqualTo("https://defs.example.org/off/attribute-completeness/1.0");
    assertThat(list.get(0).path("support").asString()).isEqualTo("plugin");
    assertThat(list.get(0).path("digest").path("value").asString())
        .isEqualTo("9e2efca934af8ac63cd33de17381b3641b0ef24031fb6eeb06e216d3099e282d");
    assertThat(list.get(1).path("support").asString()).isEqualTo("generic-only");
    // also with a token
    assertThat(api.get(SUPPORTED, SUPPORTED, "not-a-token").status()).isEqualTo(200);
  }

  @Test
  void ac9WithoutDefinitionsTheListingIsEmpty() {
    Javalin plain = OvaServer.create(0, () -> true, OpenApiDocument.loadAsJson()).start();
    try {
      ApiHarness.Answer answer = new ApiHarness(plain).get(SUPPORTED, SUPPORTED, null);
      assertThat(answer.status()).isEqualTo(200);
      assertThat(answer.json().path("definitions")).isEmpty();
      // and without a gateway an evaluation answers 503
      ApiHarness.Answer evaluation =
          new ApiHarness(plain)
              .post(EVALUATIONS, EVALUATIONS, null, "application/json", ascii("{}"));
      assertThat(evaluation.code()).isEqualTo("GATEWAY_NOT_CONFIGURED");
    } finally {
      plain.stop();
    }
  }

  // --- sign-in ---------------------------------------------------------------------------------

  @Test
  void ac11SignInAndTheEvaluateRole() {
    String org = org();
    assertThat(api.post(EVALUATIONS, EVALUATIONS, null, "application/json", ascii("{}")).code())
        .isEqualTo("AUTHENTICATION_FAILED");
    assertThat(
            api.post(
                    EVALUATIONS,
                    EVALUATIONS,
                    token(org, List.of("ova:policy-admin")),
                    "application/json",
                    ascii("{}"))
                .code())
        .isEqualTo("ROLE_MISSING");
  }

  // --- evaluations -----------------------------------------------------------------------------

  @Test
  void multipartWithProfileAndReportGivesFit() {
    String org = org();
    publish(org, appendix.policy);
    byte[] report = appendix.report("https://validator.example/reports/r1");
    ArtifactRef reportRef = Appendix.ref("https://validator.example/reports/r1.jwt", report);
    byte[] request = appendix.request(appendix.policyRef(), List.of(reportRef));

    ApiHarness.Answer answer =
        postMultipart(
            evaluator(org),
            "",
            multipart("file", report, "request", request, "file", appendix.profile));

    assertThat(answer.status())
        .as(new String(answer.bytes(), StandardCharsets.UTF_8))
        .isEqualTo(200);
    JsonNode body = answer.json();
    assertThat(body.propertyNames()).containsExactly("decision", "request", "record");
    JsonNode decision = body.path("decision");
    assertThat(decision.path("result").asString()).isEqualTo("FIT");
    assertThat(decision.path("decidedAt").asString()).isEqualTo("2026-11-28T12:00:05Z");
    assertThat(decision.path("evaluator").path("id").asString()).isEqualTo("https://ova.test/ova");
    assertThat(decision.path("request").path("digest").path("value").asString())
        .isEqualTo(Appendix.sha(request).value());
    assertThat(body.path("request")).isEqualTo(ApiHarness.JSON.readTree(request));
    JsonNode record = body.path("record");
    assertThat(record.path("reports").get(0).path("status").asString()).isEqualTo("accepted");
    assertThat(record.path("trustPolicy").path("state").asString()).isEqualTo("authorized");
    assertThat(record.path("definitions").get(0).path("support").asString()).isEqualTo("plugin");
    JsonNode artifacts = record.path("resolution").path("artifacts");
    assertThat(artifacts.get(0).path("source").asString()).isEqualTo("supplied");
    assertThat(artifacts.get(1).path("source").asString()).isEqualTo("policy-store");
    assertThat(new String(answer.bytes(), StandardCharsets.UTF_8)).doesNotContain("f0.json");
    assertThat(budget.used()).isZero();
  }

  @Test
  void ac7TheCliGivesTheSameDecisionRequestAndRecordAsTheApi() throws IOException {
    String org = org();
    publish(org, appendix.policy);
    byte[] good = appendix.report("https://validator.example/reports/p1");
    byte[] stranger =
        appendix.report(
            "https://validator.example/reports/p2", "987", "1000", "0.987", appendix.stranger);
    byte[] unused = "unused".getBytes(StandardCharsets.UTF_8);
    List<ArtifactRef> reports =
        List.of(
            Appendix.ref("https://validator.example/reports/p1.jwt", good),
            Appendix.ref("https://validator.example/reports/p2.jwt", stranger),
            Appendix.ref("https://validator.example/reports/p3.jwt", new byte[] {3}));
    byte[] request = appendix.request(appendix.policyRef(), reports);

    ApiHarness.Answer answer =
        postMultipart(
            evaluator(org),
            "",
            multipart(
                "request",
                request,
                "file",
                appendix.profile,
                "file",
                good,
                "file",
                stranger,
                "file",
                unused));
    assertThat(answer.status()).isEqualTo(200);

    Path cli = Files.createDirectories(folder.resolve("cli-" + UUID.randomUUID()));
    Path requestFile = Files.write(cli.resolve("request.json"), request);
    Path policyFile = Files.write(cli.resolve("policy.json"), appendix.policy);
    List<String> args = new ArrayList<>();
    args.addAll(
        List.of(
            "evaluate",
            "--json",
            "--request",
            requestFile.toString(),
            "--policy",
            policyFile.toString(),
            "--decided-at",
            "2026-11-28T12:00:05Z"));
    int i = 0;
    for (byte[] file : List.of(appendix.profile, good, stranger, unused)) {
      args.add("--file");
      args.add(Files.write(cli.resolve("f" + i++), file).toString());
    }
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    int code =
        Ova.commandLine(
                Map.of(
                    "OVA_DEFINITIONS_DIR",
                    folder.toString(),
                    "OVA_EVALUATOR_ID",
                    "https://ova.test/ova",
                    "OVA_VERSION",
                    "9.9.9",
                    "OVA_EVALUATION_MAX_TOTAL_BYTES",
                    Long.toString(Resolver.MAX_TOTAL_BYTES)),
                stdout)
            .execute(args.toArray(String[]::new));
    assertThat(code).isZero();

    JsonNode fromApi = answer.json();
    JsonNode fromCli = ApiHarness.JSON.readTree(stdout.toByteArray());
    ObjectNode apiDecision = (ObjectNode) fromApi.path("decision");
    ObjectNode cliDecision = (ObjectNode) fromCli.path("decision");
    assertThat(cliDecision.path("id").asString()).startsWith("urn:uuid:");
    apiDecision.remove(List.of("id", "decidedAt"));
    cliDecision.remove(List.of("id", "decidedAt"));
    assertThat(cliDecision).isEqualTo(apiDecision);
    assertThat(fromApi.path("decision").path("result").asString()).isEqualTo("FIT");
    assertThat(fromCli.path("request")).isEqualTo(fromApi.path("request"));
    ObjectNode apiRecord = (ObjectNode) fromApi.path("record");
    ObjectNode cliRecord = (ObjectNode) fromCli.path("record");
    assertThat(cliRecord.path("resolution").path("unusedFiles"))
        .isEqualTo(apiRecord.path("resolution").path("unusedFiles"));
    apiRecord.remove("resolution");
    cliRecord.remove("resolution");
    // PROJ-12 AC-15: only a version in the organisation's store has a kind; the CLI reads files
    assertThat(apiRecord.path("trustPolicy").path("kind").asString()).isEqualTo("published");
    assertThat(cliRecord.path("trustPolicy").has("kind")).isFalse();
    ((ObjectNode) apiRecord.path("trustPolicy")).remove("kind");
    assertThat(cliRecord).isEqualTo(apiRecord);
  }

  @Test
  void jsonBodyWithMissingProfileAndReport() {
    String org = org();
    publish(org, appendix.policy);
    ArtifactRef missing = Appendix.ref("https://validator.example/reports/m.jwt", new byte[] {7});
    byte[] request = appendix.request(appendix.policyRef(), List.of(missing));

    ApiHarness.Answer answer =
        api.post(
            EVALUATIONS, EVALUATIONS, evaluator(org), "application/json; charset=utf-8", request);

    assertThat(answer.status()).isEqualTo(200);
    JsonNode decision = answer.json().path("decision");
    assertThat(decision.path("evaluationStatus").asString()).isEqualTo("error");
    assertThat(decision.path("errors").get(0).path("code").asString()).isEqualTo("INVALID_PROFILE");
    JsonNode record = answer.json().path("record");
    assertThat(record.path("reports").get(0).path("status").asString()).isEqualTo("not-checked");
    assertThat(record.path("definitions")).isEmpty();
    assertThat(record.path("resolution").path("artifacts").get(0).path("outcome").asString())
        .isEqualTo("missing");
  }

  /** PROJ-14, AC-1, AC-2, AC-4, EC-5, EC-6: a policy pinned by a location id, by digest. */
  @Test
  void aPolicyPinnedByALocationIsMatchedByDigestWithinTheOrganisation() {
    String org = org();
    String other = org();
    publish(org, appendix.policy);
    publish(other, appendix.policy);
    byte[] report = appendix.report("https://validator.example/reports/r1");
    ArtifactRef reportRef = Appendix.ref("https://validator.example/reports/r1.jwt", report);
    ArtifactRef byLocation =
        new ArtifactRef(Appendix.POLICY_ID + "/3.json", appendix.policyRef().digest());
    byte[] byId = appendix.request(appendix.policyRef(), List.of(reportRef));
    byte[] byLoc = appendix.request(byLocation, List.of(reportRef));

    JsonNode expected =
        postMultipart(
                evaluator(org),
                "?decidedAt=2026-11-28T12:00:05Z",
                multipart("request", byId, "file", appendix.profile, "file", report))
            .json();
    for (String caller : List.of(org, other)) {
      ApiHarness.Answer answer =
          postMultipart(
              evaluator(caller),
              "?decidedAt=2026-11-28T12:00:05Z",
              multipart("request", byLoc, "file", appendix.profile, "file", report));
      assertThat(answer.status()).isEqualTo(200);
      JsonNode decision = answer.json().path("decision");
      assertThat(decision.path("result").asString()).isEqualTo("FIT");
      assertThat(decision.path("requirementResults"))
          .isEqualTo(expected.path("decision").path("requirementResults"));
      assertThat(decision.path("limitations"))
          .isEqualTo(expected.path("decision").path("limitations"));
      JsonNode policy = answer.json().path("record").path("trustPolicy");
      assertThat(policy.path("id").asString()).isEqualTo(byLocation.id());
      assertThat(policy.path("digest").path("value").asString())
          .isEqualTo(byLocation.digest().value());
      assertThat(policy.path("state").asString()).isEqualTo("authorized");
      JsonNode resolved = answer.json().path("record").path("resolution").path("artifacts").get(1);
      assertThat(resolved.path("source").asString()).isEqualTo("policy-store");
      assertThat(resolved.path("id").asString()).isEqualTo(byLocation.id());
    }

    // AC-4: bytes only another organisation holds are not in store, as unknown bytes
    byte[] onlyOther = appendix.policyVersion("7");
    publish(other, onlyOther);
    byte[] foreign =
        appendix.request(
            new ArtifactRef(Appendix.POLICY_ID + "/7.json", Appendix.sha(onlyOther)), List.of());
    byte[] unknown =
        appendix.request(
            new ArtifactRef(Appendix.POLICY_ID + "/8.json", Appendix.sha(ascii("none"))),
            List.of());
    JsonNode foreignAnswer =
        api.post(EVALUATIONS, EVALUATIONS, evaluator(org), "application/json", foreign).json();
    JsonNode unknownAnswer =
        api.post(EVALUATIONS, EVALUATIONS, evaluator(org), "application/json", unknown).json();
    for (JsonNode answer : List.of(foreignAnswer, unknownAnswer)) {
      assertThat(answer.path("decision").path("errors").toString()).contains("POLICY_UNAVAILABLE");
      assertThat(answer.path("record").path("trustPolicy").path("state").asString())
          .isEqualTo("not-in-store");
      assertThat(answer.path("record").path("trustPolicy").has("kind")).isFalse();
    }
    // the same codes; the messages name only what the caller pinned
    assertThat(foreignAnswer.path("decision").path("errors").findValuesAsString("code"))
        .isEqualTo(unknownAnswer.path("decision").path("errors").findValuesAsString("code"));
    assertThat(foreignAnswer.toString()).doesNotContain(other);

    // EC-5: retired only
    api.post(
        "/v1/policies/sha256/{hex}/retire",
        "/v1/policies/sha256/" + Appendix.sha(onlyOther).value() + "/retire",
        token(other, List.of("ova:policy-admin")),
        null,
        null);
    JsonNode retired =
        api.post(EVALUATIONS, EVALUATIONS, evaluator(other), "application/json", foreign).json();
    assertThat(retired.path("decision").path("errors").toString()).contains("POLICY_UNAVAILABLE");
    assertThat(retired.path("record").path("trustPolicy").path("state").asString())
        .isEqualTo("retired");
  }

  @Test
  void retiredPolicyAndBytesThatAreNotJson() {
    String org = org();
    byte[] old = appendix.policyVersion("1");
    publish(org, old);
    api.post(
        "/v1/policies/sha256/{hex}/retire",
        "/v1/policies/sha256/" + Appendix.sha(old).value() + "/retire",
        token(org, List.of("ova:policy-admin")),
        null,
        null);
    byte[] request =
        appendix.request(new ArtifactRef(Appendix.POLICY_ID, Appendix.sha(old)), List.of());

    JsonNode retired =
        api.post(EVALUATIONS, EVALUATIONS, evaluator(org), "application/json", request).json();
    assertThat(retired.path("decision").path("errors").toString()).contains("POLICY_UNAVAILABLE");
    assertThat(retired.path("record").path("trustPolicy").path("state").asString())
        .isEqualTo("retired");

    ApiHarness.Answer garbage =
        api.post(EVALUATIONS, EVALUATIONS, evaluator(org), "application/json", new byte[0]);
    assertThat(garbage.status()).isEqualTo(200);
    assertThat(garbage.json().path("request").isNull()).isTrue();
    assertThat(garbage.json().path("decision").path("request").path("id").asString())
        .isEqualTo("urn:ova:unreadable-request");
    assertThat(garbage.json().path("record").path("trustPolicy").isNull()).isTrue();
  }

  @Test
  void ac15OtherMediaTypes() {
    String token = evaluator(org());
    assertThat(api.post(EVALUATIONS, EVALUATIONS, token, "text/plain", ascii("{}")).code())
        .isEqualTo("UNSUPPORTED_MEDIA_TYPE");
    assertThat(api.post(EVALUATIONS, EVALUATIONS, token, null, ascii("{}")).code())
        .isEqualTo("UNSUPPORTED_MEDIA_TYPE");
  }

  @Test
  void ac14BrokenMultipartBodies() {
    String token = evaluator(org());
    byte[] request = ascii("{}");
    assertThat(postMultipart(token, "", multipart("file", request)).code())
        .isEqualTo("INVALID_BODY");
    assertThat(postMultipart(token, "", multipart("request", request, "request", request)).code())
        .isEqualTo("INVALID_BODY");
    assertThat(postMultipart(token, "", multipart("request", request, "other", request)).code())
        .isEqualTo("INVALID_BODY");
    assertThat(postMultipart(token, "", ascii("no parts at all")).code()).isEqualTo("INVALID_BODY");
    assertThat(
            api.post(
                    EVALUATIONS,
                    EVALUATIONS,
                    token,
                    "multipart/form-data",
                    multipart("request", request))
                .code())
        .isEqualTo("INVALID_BODY");
    ApiHarness.Answer ok = postMultipart(token, "", multipart("request", request));
    assertThat(ok.status()).isEqualTo(200);
  }

  @Test
  void decidedAtParameter() {
    String token = evaluator(org());
    byte[] request = appendix.request(appendix.policyRef(), List.of());
    assertThat(
            api.post(
                    EVALUATIONS,
                    EVALUATIONS + "?decidedAt=yesterday",
                    token,
                    "application/json",
                    request)
                .code())
        .isEqualTo("INVALID_DECIDED_AT");
    assertThat(
            api.post(
                    EVALUATIONS,
                    EVALUATIONS + "?decidedAt=2030-01-01T00:00:00Z&decidedAt=2030-01-01T00:00:00Z",
                    token,
                    "application/json",
                    request)
                .code())
        .isEqualTo("INVALID_DECIDED_AT");
    assertThat(
            api.post(
                    EVALUATIONS,
                    EVALUATIONS + "?decidedAt=2026-11-27T00:00:00Z",
                    token,
                    "application/json",
                    request)
                .code())
        .isEqualTo("DECIDED_AT_BEFORE_EVALUATED_AT");
    JsonNode later =
        api.post(
                EVALUATIONS,
                EVALUATIONS + "?decidedAt=2030-01-01T00:00:00Z",
                token,
                "application/json",
                request)
            .json();
    assertThat(later.path("decision").path("decidedAt").asString())
        .isEqualTo("2030-01-01T00:00:00Z");
    byte[] future =
        new String(request, StandardCharsets.UTF_8)
            .replace(Appendix.EVALUATED_AT, "2026-12-01T00:00:00Z")
            .getBytes(StandardCharsets.UTF_8);
    ApiHarness.Answer problem =
        api.post(EVALUATIONS, EVALUATIONS, token, "application/json", future);
    assertThat(problem.code()).isEqualTo("EVALUATED_AT_IN_FUTURE");
    assertThat(problem.json().path("detail").asString())
        .contains("decidedAt")
        .contains("evaluatedAt");
  }

  @Test
  void ac37BodiesOverTheLimit() {
    String token = evaluator(org());
    byte[] big = new byte[(int) MAX_BODY + 1];
    assertThat(api.post(EVALUATIONS, EVALUATIONS, token, "application/json", big).code())
        .isEqualTo("REQUEST_TOO_LARGE");
    assertThat(api.postChunked(EVALUATIONS, EVALUATIONS, token, big).code())
        .isEqualTo("REQUEST_TOO_LARGE");
    ApiHarness.Answer chunked = api.postChunked(EVALUATIONS, EVALUATIONS, token, ascii("not json"));
    assertThat(chunked.status()).isEqualTo(200);
    assertThat(budget.used()).isZero();
  }

  @Test
  void ac40NoRoomInTheBudget() throws Exception {
    String token = evaluator(org());
    try (ByteBudget.Lease hog = budget.open()) {
      hog.take(budget.capacity());
      ApiHarness.Answer answer =
          api.post(EVALUATIONS, EVALUATIONS, token, "application/json", ascii("{}"));
      assertThat(answer.status()).isEqualTo(503);
      assertThat(answer.code()).isEqualTo("EVALUATION_CAPACITY");
      assertThat(answer.header("Retry-After")).isEqualTo("5");
    }
  }

  @Test
  void ac43OneLogLinePerEvaluationWithoutContent() {
    Logger logger = (Logger) LoggerFactory.getLogger(SignedInApi.class);
    Logger evaluationLogger = (Logger) LoggerFactory.getLogger(EvaluationApi.class);
    ListAppender<ILoggingEvent> appender = LogCapture.listAppender();
    appender.start();
    logger.addAppender(appender);
    evaluationLogger.addAppender(appender);
    String org = org();
    try {
      api.post(EVALUATIONS, EVALUATIONS, evaluator(org), "application/json", ascii("{\"x\":1}"));
      api.post(EVALUATIONS, EVALUATIONS, evaluator(org), "text/plain", ascii("{}"));
      api.post(EVALUATIONS, EVALUATIONS, null, "application/json", ascii("{}"));
    } finally {
      logger.detachAppender(appender);
      evaluationLogger.detachAppender(appender);
    }
    List<String> lines =
        appender.list.stream()
            .map(JsonLineEncoder::line)
            .map(l -> l.replaceFirst("^\\{\"ts\":\"[^\"]+\",", "{"))
            .toList();
    assertThat(lines).hasSize(3);
    assertThat(lines.get(0))
        .matches(
            "\\{\"level\":\"INFO\",\"event\":\"evaluation.decided\",\"requestId\":\"[^\"]+\","
                + "\"id\":\"[^\"]+\",\"kind\":\"supplied\",\"evaluationStatus\":\"error\","
                + "\"result\":null,\"errors\":\\[\"INVALID_REQUEST\"\\],\"reports\":0,"
                + "\"resolvedBytes\":0,\"durationMs\":\\d+}");
    assertThat(lines.get(1))
        .contains("\"event\":\"evaluation.refused\"")
        .contains("\"code\":\"UNSUPPORTED_MEDIA_TYPE\"");
    assertThat(lines.get(2)).contains("\"code\":\"AUTHENTICATION_FAILED\"");
    assertThat(String.join("\n", lines)).doesNotContain(org).doesNotContain("\"x\"");
  }

  static HttpRequest.BodyPublisher none() {
    return HttpRequest.BodyPublishers.noBody();
  }
}
