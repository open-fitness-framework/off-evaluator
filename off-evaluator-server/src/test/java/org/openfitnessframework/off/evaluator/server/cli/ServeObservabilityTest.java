package org.openfitnessframework.off.evaluator.server.cli;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.evaluator.db.DatabaseMigrator;
import org.openfitnessframework.off.evaluator.observe.RequestId;
import org.openfitnessframework.off.evaluator.server.Appendix;
import org.openfitnessframework.off.evaluator.server.LogCapture;
import org.openfitnessframework.off.evaluator.server.MutableClock;
import org.openfitnessframework.off.evaluator.server.TestDatabase;
import org.openfitnessframework.off.evaluator.server.TestGateway;
import org.openfitnessframework.off.evaluator.server.TestPolicies;
import picocli.CommandLine;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * PROJ-13 against a running {@code ova serve} with metrics on, a gateway and an OFC stand-in:
 * request ids (AC-8, AC-9, EC-1), the access log (AC-10, EC-3), the events of a policy change and
 * an evaluation (AC-6, AC-11), the management port (AC-16), the metric list (AC-18, AC-19) and
 * exact counter changes between two scrapes (AC-20).
 */
class ServeObservabilityTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String ORG = "org-obs-7f3a";
  private static final String SUB = "alice-obs-\"quoted\"";
  private static final String OFC_ISSUER = "https://issuer.ofc.test";

  @TempDir static Path dir;

  private static EmbeddedPostgres postgres;
  private static TestGateway gateway;
  private static HttpServer ofc;
  private static final Map<String, String> OFC_REQUEST_IDS = new ConcurrentHashMap<>();
  private static Appendix appendix;
  private static ServeCommand serve;
  private static CompletableFuture<Integer> exit;
  private static LogCapture logs;
  private static int metricsPort;
  private static String admin;
  private static String evaluator;
  private static final HttpClient CLIENT = HttpClient.newHttpClient();

  @BeforeAll
  static void start() throws Exception {
    postgres = EmbeddedPostgres.start();
    new DatabaseMigrator().migrate(TestDatabase.settings(postgres));
    gateway = new TestGateway();
    appendix = new Appendix();
    ofc = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    ofc.createContext("/", ServeObservabilityTest::ofc);
    ofc.start();
    Path definitions = Files.createDirectory(dir.resolve("definitions"));
    Files.write(definitions.resolve("completeness.json"), appendix.completeness);
    try (ServerSocket free = new ServerSocket(0)) {
      metricsPort = free.getLocalPort();
    }
    Map<String, String> env =
        new HashMap<>(TestDatabase.environment(TestDatabase.settings(postgres), dir));
    env.put("OVA_GATEWAY_ISSUER", TestGateway.ISSUER);
    env.put("OVA_GATEWAY_AUDIENCE", TestGateway.AUDIENCE);
    env.put("OVA_GATEWAY_JWKS_URL", gateway.jwksUrl().toString());
    env.put("OVA_FETCH_ALLOWED_HOSTS", "127.0.0.1");
    env.put("OVA_OFC_BASE_URL", "http://127.0.0.1:" + ofc.getAddress().getPort() + "/ofc/");
    env.put("OVA_DEFINITIONS_DIR", definitions.toString());
    env.put("OVA_METRICS_ENABLED", "true");
    env.put("OVA_METRICS_PORT", String.valueOf(metricsPort));
    env.put("OVA_VERSION", "1.2.3");
    env.put("OVA_COMMIT", "0123abc");
    Instant now = Instant.now();
    logs = new LogCapture();
    serve = new ServeCommand(env, new MutableClock(now));
    CommandLine line = new CommandLine(serve);
    line.setErr(new PrintWriter(new StringWriter(), true));
    exit = CompletableFuture.supplyAsync(() -> line.execute("--port", "0"));
    admin = gateway.es256(TestGateway.claims(now, SUB, ORG, "ova:policy-admin"));
    evaluator = gateway.es256(TestGateway.claims(now, "bob-obs", ORG, "ova:evaluate"));
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    while (System.nanoTime() < deadline && !exit.isDone()) {
      if (serve.boundPort() > 0 && get("/v1/caller", admin, null).statusCode() == 200) {
        return;
      }
      TimeUnit.MILLISECONDS.sleep(50);
    }
    throw new IllegalStateException("the server did not sign in");
  }

  @AfterAll
  static void stop() throws Exception {
    serve.stop();
    assertThat(exit.get(30, TimeUnit.SECONDS)).isZero();
    logs.close();
    ofc.stop(0);
    gateway.close();
    postgres.close();
  }

  /** The OFC stand-in: the Appendix A profile by digest, an empty issuer directory, readyz. */
  private static void ofc(HttpExchange exchange) throws IOException {
    try (exchange) {
      String path = exchange.getRequestURI().getRawPath();
      String id = exchange.getRequestHeaders().getFirst(RequestId.HEADER);
      OFC_REQUEST_IDS.put(path, id == null ? "" : id);
      byte[] body = new byte[0];
      int status = 404;
      if (path.equals("/ofc/artifacts/sha256/" + TestPolicies.sha256(appendix.profile))) {
        body = appendix.profile;
        status = 200;
      } else if (path.equals("/ofc/readyz")) {
        status = 200;
      }
      exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
      try (OutputStream out = exchange.getResponseBody()) {
        out.write(body);
      }
    }
  }

  private static HttpResponse<String> get(String path, @Nullable String token, @Nullable String id)
      throws IOException, InterruptedException {
    return send("GET", path, token, id, null, null);
  }

  private static HttpResponse<String> send(
      String method,
      String path,
      @Nullable String token,
      @Nullable String id,
      @Nullable String type,
      byte @Nullable [] body)
      throws IOException, InterruptedException {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + serve.boundPort() + path))
            .timeout(Duration.ofSeconds(30))
            .method(
                method,
                body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofByteArray(body));
    if (token != null) {
      request.header("Authorization", "Bearer " + token);
    }
    if (id != null) {
      request.header(RequestId.HEADER, id);
    }
    if (type != null) {
      request.header("Content-Type", type);
    }
    return CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }

  private static HttpResponse<String> management(String path)
      throws IOException, InterruptedException {
    return CLIENT.send(
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + metricsPort + path))
            .timeout(Duration.ofSeconds(10))
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }

  /** Every {@code ova_*_total} series of a scrape with its value. */
  private static Map<String, Double> counters() throws IOException, InterruptedException {
    HttpResponse<String> metrics = management("/metrics");
    assertThat(metrics.statusCode()).isEqualTo(200);
    Map<String, Double> counters = new TreeMap<>();
    for (String line : metrics.body().lines().toList()) {
      if (line.startsWith("ova_") && line.contains("_total")) {
        int space = line.lastIndexOf(' ');
        counters.put(line.substring(0, space), Double.parseDouble(line.substring(space + 1)));
      }
    }
    return counters;
  }

  private static Map<String, Double> changes(
      Map<String, Double> before, Map<String, Double> after) {
    Map<String, Double> changes = new TreeMap<>();
    after.forEach((series, value) -> {
      double delta = value - before.getOrDefault(series, 0.0);
      if (delta != 0) {
        changes.put(series, delta);
      }
    });
    return changes;
  }

  @Test
  void ac20CountersChangeExactlyByWhatHappened() throws Exception {
    Map<String, Double> before = counters();

    HttpResponse<String> published =
        send("POST", "/v1/policies", admin, "obs-publish.1", "application/json", appendix.policy);
    assertThat(published.statusCode()).isEqualTo(201);
    assertThat(published.headers().firstValue(RequestId.HEADER)).hasValue("obs-publish.1");

    HttpResponse<String> evaluated =
        send(
            "POST",
            "/v1/evaluations",
            evaluator,
            "obs-eval-1",
            "application/json",
            appendix.request(appendix.policyRef(), List.of()));
    assertThat(evaluated.statusCode()).as(evaluated.body()).isEqualTo(200);
    JsonNode decision = JSON.readTree(evaluated.body()).path("decision");

    HttpResponse<String> refused =
        send("POST", "/v1/evaluations", evaluator, null, "text/plain", new byte[] {'{', '}'});
    assertThat(refused.statusCode()).isEqualTo(415);

    byte[] draftRequest =
        ("{\"id\":\"https://org.example/policies/obs\",\"version\":\"1\",\"trustedIssuers\":[{"
                + "\"issuer\":\""
                + OFC_ISSUER
                + "\",\"keys\":{\"from\":\"ofc\"},\"allowedDefinitions\":[{\"id\":"
                + "\"https://defs.example/d1\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
                + TestPolicies.sha256("d1")
                + "\"}}]}]}")
            .getBytes(StandardCharsets.UTF_8);
    HttpResponse<String> drafted =
        send("POST", "/v1/policies/drafts", admin, "obs-draft-1", "application/json", draftRequest);
    assertThat(drafted.statusCode()).as(drafted.body()).isEqualTo(422);

    Map<String, Double> changes = changes(before, counters());

    String status = decision.path("evaluationStatus").asString();
    String result = decision.path("result").isNull() ? "none" : decision.path("result").asString();
    Map<String, Double> expected = new TreeMap<>();
    expected.put(
        "ova_http_requests_total{code=\"none\",method=\"POST\",route=\"/v1/policies\",status=\"201\"}",
        1.0);
    expected.put(
        "ova_http_requests_total{code=\"none\",method=\"POST\",route=\"/v1/evaluations\",status=\"200\"}",
        1.0);
    expected.put(
        "ova_http_requests_total{code=\"UNSUPPORTED_MEDIA_TYPE\",method=\"POST\","
            + "route=\"/v1/evaluations\",status=\"415\"}",
        1.0);
    expected.put(
        "ova_http_requests_total{code=\"DRAFT_FAILED\",method=\"POST\","
            + "route=\"/v1/policies/drafts\",status=\"422\"}",
        1.0);
    expected.put(
        "ova_evaluations_total{kind=\"supplied\",result=\""
            + result
            + "\",status=\""
            + status
            + "\",trust=\"curated\"}",
        1.0);
    List<String> codes = new ArrayList<>();
    decision.path("errors").forEach(e -> codes.add(e.path("code").asString()));
    codes.stream()
        .distinct()
        .forEach(code -> expected.put("ova_evaluation_errors_total{code=\"" + code + "\"}", 1.0));
    expected.put("ova_evaluation_admissions_total{result=\"immediate\"}", 1.0);
    expected.put("ova_artifact_resolutions_total{result=\"resolved\",source=\"ofc\"}", 1.0);
    expected.put("ova_artifact_resolutions_total{result=\"resolved\",source=\"store\"}", 1.0);
    expected.put(
        "ova_policy_changes_total{action=\"published\",code=\"none\",result=\"changed\"}", 1.0);
    expected.put("ova_policy_drafts_total{code=\"DRAFT_FAILED\",result=\"refused\"}", 1.0);
    expected.put("ova_draft_fetches_total{result=\"status\",source=\"ofc-directory\"}", 1.0);
    assertThat(changes).isEqualTo(expected);
    // the labelled histograms exist once something was observed
    assertThat(management("/metrics").body())
        .contains("ova_evaluation_duration_seconds_bucket{kind=\"supplied\",trust=\"curated\"")
        .contains("ova_artifact_fetch_duration_seconds_bucket{source=\"ofc\"");

    // AC-9: the OFC got the request id with the artifact and the directory lookup
    assertThat(OFC_REQUEST_IDS)
        .containsEntry(
            "/ofc/artifacts/sha256/" + TestPolicies.sha256(appendix.profile), "obs-eval-1")
        .containsEntry("/ofc/v1/issuers", "obs-draft-1");

    // AC-6: the policy change with sub, and no other event has sub
    ILoggingEvent change =
        logs.events("policy.change").stream()
            .filter(e -> "obs-publish.1".equals(e.getMDCPropertyMap().get("requestId")))
            .findFirst()
            .orElseThrow();
    assertThat(LogCapture.fields(change))
        .containsEntry("action", "published")
        .containsEntry("result", "changed")
        .containsEntry("digest", TestPolicies.sha256(appendix.policy))
        .containsEntry("sub", SUB)
        .doesNotContainKey("code");
    assertThat(logs.events())
        .filteredOn(e -> !"policy.change".equals(e.getMessage()))
        .allSatisfy(e -> assertThat(LogCapture.fields(e)).doesNotContainKey("sub"));

    // AC-11: the decision's event, found by the decision's id, with the request id
    ILoggingEvent decided =
        logs.events("evaluation.decided").stream()
            .filter(e -> decision.path("id").asString().equals(LogCapture.fields(e).get("id")))
            .findFirst()
            .orElseThrow();
    assertThat(decided.getMDCPropertyMap()).containsEntry("requestId", "obs-eval-1");
    assertThat(LogCapture.fields(decided))
        .containsEntry("kind", "supplied")
        .containsEntry("evaluationStatus", status)
        .containsKeys("result", "errors", "reports", "resolvedBytes", "durationMs");

    // AC-8, AC-10: http.request with the route template at INFO, every line of the call with the id
    assertThat(logs.events())
        .filteredOn(e -> "obs-eval-1".equals(e.getMDCPropertyMap().get("requestId")))
        .extracting(ILoggingEvent::getMessage)
        .contains("http.request", "evaluation.decided", "artifact.fetch");
    ILoggingEvent access =
        logs.events("http.request").stream()
            .filter(e -> "obs-eval-1".equals(e.getMDCPropertyMap().get("requestId")))
            .findFirst()
            .orElseThrow();
    assertThat(access.getLevel()).isEqualTo(Level.INFO);
    assertThat(LogCapture.fields(access))
        .containsEntry("method", "POST")
        .containsEntry("route", "/v1/evaluations")
        .containsEntry("status", 200)
        .containsKey("durationMs");

    // AC-15: no organisation, token or body in any line
    String lines = logs.lines();
    assertThat(lines)
        .doesNotContain(ORG)
        .doesNotContain(admin.split("\\.", -1)[1].substring(0, 20));
  }

  @Test
  void ac8Ec1RequestIdsAreTakenOverOrGeneratedOnEveryResponse() throws Exception {
    HttpResponse<String> taken = get("/livez", null, "abc.DEF_123-x");
    assertThat(taken.headers().firstValue(RequestId.HEADER)).hasValue("abc.DEF_123-x");
    for (String bad : new String[] {"", "a".repeat(129), "bad id", "ä"}) {
      HttpResponse<String> generated = get("/readyz", null, bad.isEmpty() ? null : bad);
      String id = generated.headers().firstValue(RequestId.HEADER).orElseThrow();
      assertThat(id).isNotEqualTo(bad);
      assertThat(RequestId.isValid(id)).isTrue();
    }
    assertThat(RequestId.isValid("a".repeat(128))).isTrue();
    HttpResponse<String> problem = get("/v1/policies", null, "rid-401");
    assertThat(problem.statusCode()).isEqualTo(401);
    assertThat(problem.headers().firstValue(RequestId.HEADER)).hasValue("rid-401");

    ILoggingEvent probe =
        logs.events("http.request").stream()
            .filter(e -> "abc.DEF_123-x".equals(e.getMDCPropertyMap().get("requestId")))
            .findFirst()
            .orElseThrow();
    assertThat(probe.getLevel()).isEqualTo(Level.DEBUG);
    assertThat(LogCapture.fields(probe)).containsEntry("route", "/livez");
    ILoggingEvent refused =
        logs.events("http.request").stream()
            .filter(e -> "rid-401".equals(e.getMDCPropertyMap().get("requestId")))
            .findFirst()
            .orElseThrow();
    assertThat(refused.getLevel()).isEqualTo(Level.INFO);
    assertThat(LogCapture.fields(refused))
        .containsEntry("status", 401)
        .containsEntry("code", "AUTHENTICATION_FAILED");
  }

  @Test
  void ec3Ac16UnmatchedPathsAndMetricsOnTheApiPortUseOneRoute() throws Exception {
    HttpResponse<String> unmatched = get("/no/such/path?secret=1", null, "rid-404");
    assertThat(unmatched.statusCode()).isEqualTo(404);
    assertThat(unmatched.headers().firstValue(RequestId.HEADER)).hasValue("rid-404");
    assertThat(get("/metrics", null, null).statusCode()).isEqualTo(404);

    ILoggingEvent access =
        logs.events("http.request").stream()
            .filter(e -> "rid-404".equals(e.getMDCPropertyMap().get("requestId")))
            .findFirst()
            .orElseThrow();
    assertThat(access.getLevel()).isEqualTo(Level.DEBUG);
    assertThat(LogCapture.fields(access)).containsEntry("route", "unmatched");
    assertThat(logs.lines()).doesNotContain("secret=1", "/no/such/path");
    assertThat(management("/metrics").body())
        .contains("route=\"unmatched\"")
        .doesNotContain("/no/such");
    assertThat(management("/other").statusCode()).isEqualTo(404);
  }

  @Test
  void ac18Ac19TheMetricListWithFixedLabels() throws Exception {
    // a signed-in request, so that the query series exist whatever ran before
    assertThat(get("/v1/policies", admin, null).statusCode()).isEqualTo(200);
    HttpResponse<String> metrics = management("/metrics");
    assertThat(metrics.headers().firstValue("Content-Type").orElseThrow()).startsWith("text/plain");
    String text = metrics.body();
    assertThat(text)
        .contains("ova_build_info{commit=\"0123abc\",version=\"1.2.3\"} 1")
        .contains("ova_definitions_supported 1.0")
        .contains("ova_evaluation_memory_bytes{state=\"in_use\"}")
        .contains("ova_evaluation_memory_bytes{state=\"limit\"}")
        .contains("ova_fetch_cache_bytes ")
        .contains("ova_gateway_jwks_age_seconds ")
        .contains("ova_gateway_jwks_fetches_total{result=\"fetched\"}")
        .contains("ova_db_pool_connections{state=\"active\"}")
        .contains("ova_db_pool_connections{state=\"idle\"}")
        .contains("ova_db_pool_connections{state=\"pending\"}")
        .contains("ova_db_query_duration_seconds_bucket{query=\"policies\"")
        .contains("ova_http_request_duration_seconds_bucket{")
        .contains("# TYPE ova_http_requests_total counter")
        .contains("# TYPE ova_evaluation_resolved_bytes histogram")
        .contains("jvm_memory_used_bytes")
        .contains("process_resident_memory_bytes");
    // AC-19: no organisation, sub, digest, host or URL as a label value
    assertThat(text)
        .doesNotContain(ORG)
        .doesNotContain("alice-obs")
        .doesNotContain(TestPolicies.sha256(appendix.policy))
        .doesNotContain("127.0.0.1");
    assertThat(text.lines().filter(l -> l.startsWith("ova_")))
        .noneMatch(l -> l.contains("https://") || l.contains("http://"));
  }
}
