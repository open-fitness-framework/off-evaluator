package org.openfitnessframework.off.evaluator.server.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.evaluator.policy.StoreInput;
import org.openfitnessframework.off.evaluator.server.TestPolicies;
import picocli.CommandLine;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code ova policy draft} and {@code publish} against a stand-in OVA (PROJ-15, AC-12 to AC-25,
 * EC-4 to EC-8). The token is made at test time; no output may contain it. The TLS certificate and
 * its CA are generated at test time.
 */
class PolicyApiCommandTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String P = "https://org.example/policies/main";
  private static final String HEX = "a".repeat(64);

  @TempDir static Path keys;

  private static Path caFile;
  private static SSLContext serverTls;

  @TempDir Path dir;

  private final Map<String, String> env = new HashMap<>();
  private final ByteArrayOutputStream out = new ByteArrayOutputStream();
  private final StringWriter err = new StringWriter();
  private final List<Received> received = new CopyOnWriteArrayList<>();
  private final CountDownLatch release = new CountDownLatch(1);
  private String token;
  private Path tokenFile;
  private HttpServer server;
  private String base;
  private volatile Answer answer = new Answer(200, "application/json", "{}", Map.of());
  private Duration callTimeout = ApiClient.CALL_TIMEOUT;

  /** One request as the stand-in saw it. */
  static final class Received {
    private final String method;
    private final String path;
    private final Map<String, List<String>> headers;
    private final byte[] body;

    Received(String method, String path, Map<String, List<String>> headers, byte[] body) {
      this.method = method;
      this.path = path;
      this.headers = headers;
      this.body = body.clone();
    }

    String method() {
      return method;
    }

    String path() {
      return path;
    }

    byte[] body() {
      return body.clone();
    }

    String header(String name) {
      return headers.entrySet().stream()
          .filter(e -> e.getKey().equalsIgnoreCase(name))
          .map(e -> e.getValue().getFirst())
          .findFirst()
          .orElse("");
    }
  }

  /** What the stand-in answers. */
  record Answer(int status, String type, String body, Map<String, String> headers) {}

  @BeforeAll
  static void tls() throws Exception {
    caFile = keys.resolve("ca.pem");
    serverTls = serverContext(caFile);
  }

  @BeforeEach
  void start() throws IOException {
    token = "t-" + UUID.randomUUID();
    tokenFile = Files.writeString(dir.resolve("token"), token + "\n");
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext("/", this::handle);
    server.start();
    base = "http://127.0.0.1:" + server.getAddress().getPort() + "/ova/";
  }

  @AfterEach
  void stop() {
    release.countDown();
    server.stop(0);
    assertThat(out.toString(StandardCharsets.UTF_8) + err).doesNotContain(token);
  }

  private void handle(HttpExchange exchange) throws IOException {
    byte[] body;
    try (InputStream in = exchange.getRequestBody()) {
      body = in.readAllBytes();
    }
    received.add(
        new Received(
            exchange.getRequestMethod(),
            exchange.getRequestURI().getRawPath(),
            Map.copyOf(exchange.getRequestHeaders()),
            body));
    Answer a = answer;
    if (a.status() == 0) {
      try {
        release.await(30, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      exchange.close();
      return;
    }
    byte[] bytes = a.body().getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", a.type());
    a.headers().forEach((k, v) -> exchange.getResponseHeaders().add(k, v));
    exchange.sendResponseHeaders(a.status(), bytes.length == 0 ? -1 : bytes.length);
    if (bytes.length > 0) {
      exchange.getResponseBody().write(bytes);
    }
    exchange.close();
  }

  private ApiClient client(ApiOptions.Connection connection) {
    return new ApiClient(connection, ApiClient.CONNECT_TIMEOUT, callTimeout);
  }

  private int run(String command, String... args) {
    PolicySubcommand subcommand =
        command.equals("draft")
            ? new PolicyDraftCommand(env, out, this::client)
            : new PolicyPublishCommand(env, out, this::client);
    CommandLine line = new CommandLine(subcommand);
    line.setErr(new PrintWriter(err, true));
    line.setOut(new PrintWriter(err, true));
    return line.execute(args);
  }

  /** Runs with {@code --api} and {@code --token-file} of the stand-in. */
  private int call(String command, String... args) {
    List<String> all =
        new ArrayList<>(List.of("--api", base, "--token-file", tokenFile.toString()));
    all.addAll(List.of(args));
    return run(command, all.toArray(String[]::new));
  }

  private String stdout() {
    return out.toString(StandardCharsets.UTF_8);
  }

  private Path write(String name, byte[] bytes) throws IOException {
    return Files.write(dir.resolve(name), bytes);
  }

  private Path policyFile() throws IOException {
    return write("policy.json", TestPolicies.bytes(P, "2"));
  }

  private Path requestFile() throws IOException {
    return write(
        "request.json", "{ \"id\": \"x\" ,\"version\":\"2\"}\n".getBytes(StandardCharsets.UTF_8));
  }

  private void answer(int status, String type, String body) {
    answer = new Answer(status, type, body, Map.of());
  }

  private void problem(int status, String code, String extra) {
    answer(
        status,
        "application/problem+json",
        "{\"type\":\"https://open-fitness-framework.org/ova/problems/x\",\"title\":\"Title of "
            + code
            + "\",\"status\":"
            + status
            + ",\"detail\":\"Detail of "
            + code
            + ".\",\"code\":\""
            + code
            + "\""
            + extra
            + "}");
  }

  private static String version() {
    return "{\"id\":\""
        + P
        + "\",\"version\":\"2\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
        + HEX
        + "\"},\"size\":10,\"kind\":\"published\",\"addedAt\":\"2026-12-10T10:00:00Z\","
        + "\"addedBy\":\"admin\",\"retired\":false}";
  }

  private static String drafted(String notes, String diff) {
    return "{\"policy\":"
        + TestPolicies.json(P, "2", ",\"maxAssessmentAgeSeconds\":60")
        + ",\"notes\":"
        + notes
        + ",\"diff\":"
        + diff
        + "}";
  }

  // AC-18, AC-19, AC-13, EC-5, EC-6
  @Test
  void draftSendsTheRequestUnchangedAndWritesThePolicyIndented() throws IOException {
    Path request = requestFile();
    Path target = dir.resolve("out.json");
    Files.writeString(target, "old content");
    Files.writeString(tokenFile, token + "\r\n");
    answer(
        200,
        "application/json",
        drafted(
            "[{\"issuer\":\"https://a.example/issuer\",\"code\":\"KEY_NOT_P256\",\"kid\":\"k-rsa\"},"
                + "{\"issuer\":\"https://a.example/issuer\",\"code\":\"KEY_WITHOUT_KID\","
                + "\"position\":2},{\"code\":\"VERSION_IN_USE\"}]",
            "null"));

    assertThat(call("draft", "--request", request.toString(), "--out", target.toString())).isZero();

    Received r = received.getFirst();
    assertThat(r.method()).isEqualTo("POST");
    assertThat(r.path()).isEqualTo("/ova/v1/policies/drafts");
    assertThat(r.body()).isEqualTo(Files.readAllBytes(request));
    assertThat(r.header("Content-Type")).isEqualTo("application/json");
    assertThat(r.header("Authorization")).isEqualTo("Bearer " + token);
    String written = Files.readString(target);
    assertThat(written)
        .startsWith("{\n  \"specVersion\": \"0.3-draft\",\n  \"type\": \"TrustPolicy\",\n")
        .contains("\n  \"trustedIssuers\": [\n    {\n      \"issuer\": ")
        .endsWith("\n  \"maxAssessmentAgeSeconds\": 60\n}\n");
    assertThat(JSON.readTree(written))
        .isEqualTo(JSON.readTree(TestPolicies.json(P, "2", ",\"maxAssessmentAgeSeconds\":60")));
    assertThat(stdout())
        .isEqualTo(
            "Draft written to "
                + target
                + "\nNotes:\n"
                + "  https://a.example/issuer: KEY_NOT_P256 kid k-rsa\n"
                + "  https://a.example/issuer: KEY_WITHOUT_KID position 2\n"
                + "  VERSION_IN_USE\n"
                + "Diff: no base\n");
  }

  // AC-19
  @Test
  void draftShowsTheDiffAgainstTheBase() throws IOException {
    answer(
        200,
        "application/json",
        drafted(
            "[]",
            "{\"from\":{\"id\":\""
                + P
                + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\"b\"}},"
                + "\"to\":{\"id\":\""
                + P
                + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\"c\"}},"
                + "\"samePolicy\":true,\"digestsEqual\":false,\"noChangeInContent\":false,"
                + "\"changes\":[{\"kind\":\"removed\",\"location\":\"allowedMethods[\\\"m\\\"]\","
                + "\"oldValue\":{\"source\":\"stated\",\"value\":{\"id\":\"m\"}}}]}"));

    assertThat(
            call(
                "draft",
                "--request",
                requestFile().toString(),
                "--out",
                dir.resolve("p.json").toString()))
        .isZero();

    assertThat(stdout())
        .contains("Notes: none\n")
        .contains("Diff against the base:\n  From: " + P + " (sha-256 b)\n")
        .contains("    removed allowedMethods[\"m\"]: {\"id\":\"m\"}\n");
  }

  // AC-20
  @Test
  void draftWithJsonPrintsTheWholeAnswerAndOutIsOptional() throws IOException {
    String body = drafted("[]", "null");
    answer(200, "application/json", body);

    assertThat(call("draft", "--json", "--request", requestFile().toString())).isZero();

    assertThat(JSON.readTree(stdout())).isEqualTo(JSON.readTree(body));
    assertThat(stdout()).endsWith("}\n");
    try (var files = Files.list(dir)) {
      assertThat(files.map(f -> f.getFileName().toString())).containsOnly("token", "request.json");
    }
  }

  // AC-20, EC-4
  @Test
  void draftChecksOutBeforeSending() throws IOException {
    Path request = requestFile();

    assertThat(call("draft", "--request", request.toString())).isEqualTo(2);
    assertThat(err.toString()).contains("ova policy draft: --out is missing");
    assertThat(
            call(
                "draft",
                "--request",
                request.toString(),
                "--out",
                dir.resolve("none/p.json").toString()))
        .isEqualTo(2);
    assertThat(err.toString()).contains("the folder does not exist");
    assertThat(call("draft", "--request", request.toString(), "--out", dir.toString()))
        .isEqualTo(2);
    assertThat(
            call(
                "draft",
                "--request",
                dir.resolve("none.json").toString(),
                "--out",
                dir.resolve("p.json").toString()))
        .isEqualTo(2);
    assertThat(received).isEmpty();
  }

  // AC-16: DRAFT_FAILED with every issue
  @Test
  void draftFailedListsEveryIssue() throws IOException {
    problem(
        422,
        "DRAFT_FAILED",
        ",\"issues\":[{\"issuer\":\"https://a.example/issuer\",\"code\":\"JWKS_UNREACHABLE\","
            + "\"cause\":\"CONNECTION_REFUSED\"},{\"issuer\":\"https://b.example/issuer\","
            + "\"code\":\"JWKS_STATUS\",\"status\":404}]");

    assertThat(
            call(
                "draft",
                "--request",
                requestFile().toString(),
                "--out",
                dir.resolve("p.json").toString()))
        .isEqualTo(1);

    assertThat(err.toString())
        .contains("ova policy draft: the OVA refused the call: 422 Title of DRAFT_FAILED")
        .contains("  Detail of DRAFT_FAILED.\n")
        .contains("  issues:\n")
        .contains("    https://a.example/issuer: JWKS_UNREACHABLE cause CONNECTION_REFUSED\n")
        .contains("    https://b.example/issuer: JWKS_STATUS status 404\n");
    assertThat(stdout()).isEmpty();
    assertThat(dir.resolve("p.json")).doesNotExist();
  }

  // AC-16: DRAFT_REQUEST_INVALID with every violation
  @Test
  void anInvalidDraftRequestListsItsViolations() throws IOException {
    problem(
        400,
        "DRAFT_REQUEST_INVALID",
        ",\"violations\":[{\"pointer\":\"/trustedIssuers/0/keys\",\"code\":\"MISSING_MEMBER\"}]");

    assertThat(call("draft", "--json", "--request", requestFile().toString())).isEqualTo(1);

    assertThat(err.toString())
        .contains("  violations:\n    /trustedIssuers/0/keys: MISSING_MEMBER\n");
  }

  // AC-21: the written file publishes unchanged
  @Test
  void theWrittenFileIsPublishedUnchanged() throws IOException {
    answer(200, "application/json", drafted("[]", "null"));
    Path target = dir.resolve("p.json");
    assertThat(call("draft", "--request", requestFile().toString(), "--out", target.toString()))
        .isZero();
    answer(201, "application/json", version());

    assertThat(call("publish", target.toString())).isZero();

    assertThat(received.get(1).body()).isEqualTo(Files.readAllBytes(target));
  }

  // AC-22, AC-23
  @Test
  void publishSendsTheFileUnchangedAndSaysPublished() throws IOException {
    Path file = policyFile();
    answer(201, "application/json", version());

    assertThat(call("publish", file.toString())).isZero();

    Received r = received.getFirst();
    assertThat(r.path()).isEqualTo("/ova/v1/policies");
    assertThat(r.body()).isEqualTo(Files.readAllBytes(file));
    assertThat(r.header("Content-Type")).isEqualTo("application/json");
    assertThat(stdout())
        .isEqualTo(
            "published\n  id: "
                + P
                + "\n  version: 2\n  digest: sha-256 "
                + HEX
                + "\n  kind: published\n  added at: 2026-12-10T10:00:00Z\n");
  }

  // AC-23
  @Test
  void publishSaysAlreadyStoredFor200() throws IOException {
    answer(200, "application/json", version());

    assertThat(call("publish", policyFile().toString())).isZero();

    assertThat(stdout()).startsWith("already stored\n  id: " + P + "\n");
  }

  // AC-24
  @Test
  void publishWithJsonAddsCreated() throws IOException {
    answer(201, "application/json", version());
    assertThat(call("publish", "--json", policyFile().toString())).isZero();
    JsonNode created = JSON.readTree(stdout());
    assertThat(created.path("created").asBoolean()).isTrue();
    assertThat(created.path("addedBy").asString()).isEqualTo("admin");
    assertThat(created.path("digest").path("value").asString()).isEqualTo(HEX);

    out.reset();
    answer(200, "application/json", version());
    assertThat(call("publish", "--json", policyFile().toString())).isZero();
    assertThat(JSON.readTree(stdout()).path("created").asBoolean()).isFalse();
  }

  // AC-16: VERSION_CONFLICT and POLICY_INVALID
  @Test
  void publishShowsTheStoredDigestAndViolations() throws IOException {
    problem(
        409,
        "VERSION_CONFLICT",
        ",\"storedDigest\":{\"algorithm\":\"sha-256\",\"value\":\"" + HEX + "\"}");
    assertThat(call("publish", policyFile().toString())).isEqualTo(1);
    assertThat(err.toString())
        .contains("409 Title of VERSION_CONFLICT (VERSION_CONFLICT)")
        .contains("  stored digest: sha-256 " + HEX + "\n");

    problem(
        422,
        "POLICY_INVALID",
        ",\"violations\":[{\"pointer\":\"\",\"code\":\"JSON_SYNTAX\",\"position\":"
            + "{\"byteOffset\":3,\"line\":1,\"column\":4}}]");
    assertThat(call("publish", policyFile().toString())).isEqualTo(1);
    assertThat(err.toString())
        .contains("  violations:\n    (document): JSON_SYNTAX at byte 3 (line 1, column 4)\n");
  }

  // EC-7, AC-16: 401 and 403
  @Test
  void problemsExit1WithoutRetrying() throws IOException {
    answer =
        new Answer(
            503,
            "application/problem+json",
            "{\"title\":\"Store unavailable\",\"status\":503,\"detail\":\"Try later.\","
                + "\"code\":\"STORE_UNAVAILABLE\"}",
            Map.of("Retry-After", "30"));
    assertThat(call("publish", policyFile().toString())).isEqualTo(1);
    assertThat(err.toString()).contains("503 Store unavailable").contains("  Retry-After: 30\n");
    assertThat(received).hasSize(1);

    problem(401, "UNAUTHENTICATED", "");
    assertThat(call("publish", policyFile().toString())).isEqualTo(1);
    answer(403, "application/problem+json", "{\"title\":\"Forbidden\",\"status\":403}");
    assertThat(call("publish", policyFile().toString())).isEqualTo(1);
    assertThat(err.toString()).contains("403 Forbidden\n");
  }

  // AC-25
  @Test
  void aFileOver16MibIsNotSent() throws IOException {
    Path big = write("big.json", new byte[StoreInput.MAX_POLICY_BYTES + 1]);

    assertThat(call("publish", big.toString())).isEqualTo(2);
    assertThat(call("publish", dir.resolve("none.json").toString())).isEqualTo(2);

    assertThat(err.toString()).contains("larger than 16 MiB");
    assertThat(received).isEmpty();
  }

  // AC-17: answers that are not the API's
  @Test
  void answersThatAreNotTheApisExit3() throws IOException {
    Path file = policyFile();
    answer = new Answer(302, "text/html", "", Map.of("Location", "https://elsewhere.example/"));
    assertThat(call("publish", file.toString())).isEqualTo(3);
    assertThat(err.toString()).contains("redirect (302), which is not followed");
    for (Answer a :
        List.of(
            new Answer(200, "text/html", "<html></html>", Map.of()),
            new Answer(502, "text/html", "<html>bad gateway</html>", Map.of()),
            new Answer(201, "application/json", "{\"id\":", Map.of()),
            new Answer(201, "application/json", "{\"a\":1,\"a\":2}", Map.of()),
            new Answer(201, "application/json", "[]", Map.of()),
            new Answer(204, "application/json", "", Map.of()),
            new Answer(500, "application/problem+json", "[]", Map.of()))) {
      answer = a;
      assertThat(call("publish", file.toString())).as(a.toString()).isEqualTo(3);
    }
    answer(200, "application/json", "{\"policy\":[]}");
    assertThat(call("draft", "--json", "--request", requestFile().toString())).isEqualTo(3);
    answer(201, "application/json", drafted("[]", "null"));
    assertThat(call("draft", "--json", "--request", requestFile().toString())).isEqualTo(3);
    assertThat(err.toString()).contains("did not answer as the API");
  }

  // AC-17
  @Test
  void anUnreachableOvaExits3WithoutTheToken() throws IOException {
    int port;
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      port = socket.getLocalPort();
    }
    String api = "http://127.0.0.1:" + port + "/";

    assertThat(
            run(
                "publish",
                "--api",
                api,
                "--token-file",
                tokenFile.toString(),
                policyFile().toString()))
        .isEqualTo(3);

    assertThat(err.toString())
        .contains("ova policy publish: the OVA could not be reached at " + api + ": ")
        .contains("refused");
  }

  // AC-17
  @Test
  void anUnknownHostExits3() throws IOException {
    assertThat(
            run(
                "publish",
                "--api",
                "https://no-such-host.invalid/",
                "--token-file",
                tokenFile.toString(),
                policyFile().toString()))
        .isEqualTo(3);
    assertThat(err.toString()).contains("could not be reached at https://no-such-host.invalid/");
  }

  // AC-15, AC-17
  @Test
  void aCallLongerThanTheLimitExits3() throws IOException {
    callTimeout = Duration.ofSeconds(1);
    answer(0, "", "");

    assertThat(call("publish", policyFile().toString())).isEqualTo(3);

    assertThat(err.toString()).contains("the call took longer than 1 seconds");
  }

  // AC-12, EC-8
  @Test
  void unusableBaseUrlsExit2NamingTheSetting() throws IOException {
    Path file = policyFile();
    for (String api :
        List.of(
            "https://ova.example",
            "https://ova.example/v1",
            "http://ova.example/",
            "http://10.0.0.1/",
            "ftp://ova.example/",
            "https://ova.example/?a=1",
            "https://ova.example/#f",
            "https://user@ova.example/",
            "ova.example/",
            "mailto:a@b.example",
            "https://exa mple/")) {
      err.getBuffer().setLength(0);
      assertThat(
              run("publish", "--api", api, "--token-file", tokenFile.toString(), file.toString()))
          .as(api)
          .isEqualTo(2);
      assertThat(err.toString()).as(api).startsWith("ova policy publish: --api ");
    }
    err.getBuffer().setLength(0);
    env.put(ApiOptions.API_URL, "https://ova.example");
    assertThat(run("publish", "--token-file", tokenFile.toString(), file.toString())).isEqualTo(2);
    assertThat(err.toString()).contains("OVA_API_URL must end in /");
    env.clear();
    assertThat(run("publish", "--token-file", tokenFile.toString(), file.toString())).isEqualTo(2);
    assertThat(err.toString()).contains("pass --api or set OVA_API_URL");
    assertThat(received).isEmpty();
  }

  // AC-12
  @Test
  void httpIsAllowedOnlyForLoopback() {
    assertThat(ApiOptions.loopback("localhost")).isTrue();
    assertThat(ApiOptions.loopback("LOCALHOST")).isTrue();
    assertThat(ApiOptions.loopback("127.0.0.1")).isTrue();
    assertThat(ApiOptions.loopback("127.1.2.3")).isTrue();
    assertThat(ApiOptions.loopback("[::1]")).isTrue();
    assertThat(ApiOptions.loopback("[fe80::1]")).isFalse();
    assertThat(ApiOptions.loopback("10.0.0.1")).isFalse();
    assertThat(ApiOptions.loopback("999.0.0.1")).isFalse();
    assertThat(ApiOptions.loopback("localhost.example")).isFalse();
  }

  // AC-12, AC-13: the settings from the environment
  @Test
  void theSettingsComeFromTheEnvironment() throws IOException {
    env.put(ApiOptions.API_URL, base);
    env.put(ApiOptions.TOKEN_FILE, tokenFile.toString());
    answer(201, "application/json", version());

    assertThat(run("publish", policyFile().toString())).isZero();

    assertThat(received.getFirst().header("Authorization")).isEqualTo("Bearer " + token);
  }

  // AC-13
  @Test
  void unusableTokenFilesExit2() throws IOException {
    Path file = policyFile();
    assertThat(run("publish", "--api", base, file.toString())).isEqualTo(2);
    assertThat(err.toString()).contains("pass --token-file or set OVA_API_TOKEN_FILE");
    for (String content : List.of("", "\n", "\r\n", "a b\n", "two\nlines\n")) {
      Path t = Files.writeString(dir.resolve("t"), content);
      assertThat(run("publish", "--api", base, "--token-file", t.toString(), file.toString()))
          .as(content)
          .isEqualTo(2);
    }
    Path large = write("large", new byte[ApiOptions.MAX_TOKEN_BYTES + 1]);
    assertThat(run("publish", "--api", base, "--token-file", large.toString(), file.toString()))
        .isEqualTo(2);
    env.put(ApiOptions.TOKEN_FILE, dir.resolve("none").toString());
    assertThat(run("publish", "--api", base, file.toString())).isEqualTo(2);
    assertThat(err.toString()).contains("OVA_API_TOKEN_FILE " + dir.resolve("none"));
    assertThat(received).isEmpty();
  }

  // AC-14
  @Test
  void aCaFileWithoutACertificateExits2() throws IOException {
    Path file = policyFile();
    Path empty = Files.writeString(dir.resolve("empty.pem"), "no certificate here\n");
    assertThat(call("publish", "--ca-file", empty.toString(), file.toString())).isEqualTo(2);
    assertThat(err.toString()).contains("--ca-file " + empty + ": holds no PEM certificate");
    Path blank = Files.writeString(dir.resolve("blank.pem"), "");
    env.put(ApiOptions.CA_FILE, blank.toString());
    assertThat(call("publish", file.toString())).isEqualTo(2);
    assertThat(err.toString()).contains("OVA_API_CA_FILE " + blank);
    assertThat(call("publish", "--ca-file", dir.resolve("none").toString(), file.toString()))
        .isEqualTo(2);
    assertThat(received).isEmpty();
  }

  // AC-14, AC-17: https with the extra CA; without it the TLS connection fails
  @Test
  void theCaFileIsTrustedForTheConnection() throws IOException {
    HttpsServer https =
        HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    https.setHttpsConfigurator(new HttpsConfigurator(serverTls));
    https.createContext("/", this::handle);
    https.start();
    try {
      String api = "https://127.0.0.1:" + https.getAddress().getPort() + "/";
      answer(201, "application/json", version());
      Path file = policyFile();

      assertThat(
              run(
                  "publish",
                  "--api",
                  api,
                  "--token-file",
                  tokenFile.toString(),
                  "--ca-file",
                  caFile.toString(),
                  file.toString()))
          .isZero();
      assertThat(stdout()).startsWith("published\n");

      assertThat(
              run("publish", "--api", api, "--token-file", tokenFile.toString(), file.toString()))
          .isEqualTo(3);
      assertThat(err.toString()).contains("the TLS connection failed");
    } finally {
      https.stop(0);
    }
  }

  @Test
  void theConnectionDoesNotShowTheToken() {
    assertThat(new ApiOptions.Connection(java.net.URI.create(base), token, null).toString())
        .doesNotContain(token);
  }

  private static SSLContext serverContext(Path caFile) throws Exception {
    String password = UUID.randomUUID().toString();
    Path ca = keys.resolve("ca.p12");
    Path server = keys.resolve("server.p12");
    Path request = keys.resolve("server.csr");
    Path certificate = keys.resolve("server.pem");
    String store = "PKCS12";
    keytool(
        "-genkeypair",
        "-alias",
        "ca",
        "-keyalg",
        "EC",
        "-groupname",
        "secp256r1",
        "-dname",
        "CN=policy cli test CA",
        "-ext",
        "bc:c",
        "-validity",
        "2",
        "-storetype",
        store,
        "-keystore",
        ca.toString(),
        "-storepass",
        password);
    keytool(
        "-exportcert",
        "-rfc",
        "-alias",
        "ca",
        "-keystore",
        ca.toString(),
        "-storepass",
        password,
        "-file",
        caFile.toString());
    keytool(
        "-genkeypair",
        "-alias",
        "server",
        "-keyalg",
        "EC",
        "-groupname",
        "secp256r1",
        "-dname",
        "CN=127.0.0.1",
        "-validity",
        "2",
        "-storetype",
        store,
        "-keystore",
        server.toString(),
        "-storepass",
        password);
    keytool(
        "-certreq",
        "-alias",
        "server",
        "-keystore",
        server.toString(),
        "-storepass",
        password,
        "-file",
        request.toString());
    keytool(
        "-gencert",
        "-rfc",
        "-alias",
        "ca",
        "-keystore",
        ca.toString(),
        "-storepass",
        password,
        "-infile",
        request.toString(),
        "-outfile",
        certificate.toString(),
        "-ext",
        "SAN=ip:127.0.0.1",
        "-validity",
        "2");
    keytool(
        "-importcert",
        "-noprompt",
        "-alias",
        "ca",
        "-file",
        caFile.toString(),
        "-keystore",
        server.toString(),
        "-storepass",
        password);
    keytool(
        "-importcert",
        "-alias",
        "server",
        "-file",
        certificate.toString(),
        "-keystore",
        server.toString(),
        "-storepass",
        password);
    KeyStore keyStore = KeyStore.getInstance(store);
    try (InputStream in = Files.newInputStream(server)) {
      keyStore.load(in, password.toCharArray());
    }
    KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    kmf.init(keyStore, password.toCharArray());
    SSLContext context = SSLContext.getInstance("TLS");
    context.init(kmf.getKeyManagers(), null, null);
    return context;
  }

  private static void keytool(String... args) throws IOException, InterruptedException {
    List<String> command = new ArrayList<>();
    command.add(Path.of(System.getProperty("java.home"), "bin", "keytool").toString());
    command.addAll(List.of(args));
    Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    if (process.waitFor() != 0) {
      throw new IllegalStateException("keytool failed: " + output);
    }
  }
}
