package org.openfitnessframework.off.evaluator.server.cli;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.sun.net.httpserver.HttpServer;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.evaluator.db.DatabaseMigrator;
import org.openfitnessframework.off.evaluator.db.DatabaseSettings;
import org.openfitnessframework.off.evaluator.server.LogCapture;
import org.openfitnessframework.off.evaluator.server.TestDatabase;
import picocli.CommandLine;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** PROJ-3: {@code ova serve} with its health components, token and settings. */
class ServeHealthTest {

  private static EmbeddedPostgres postgres;
  private static HttpServer ofc;

  @TempDir Path dir;

  private final StringWriter err = new StringWriter();
  // made at test time, not a real secret
  private final String token = "test-health-" + UUID.randomUUID();

  @BeforeAll
  static void start() throws IOException {
    postgres = EmbeddedPostgres.start();
    new DatabaseMigrator().migrate(TestDatabase.settings(postgres));
    ofc = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    ofc.createContext(
        "/ofc/readyz",
        exchange -> {
          exchange.sendResponseHeaders(200, -1);
          exchange.close();
        });
    ofc.start();
  }

  @AfterAll
  static void stop() throws IOException {
    ofc.stop(0);
    postgres.close();
  }

  private Map<String, String> environment(DatabaseSettings database, Map<String, String> extra)
      throws IOException {
    Map<String, String> env = new HashMap<>(TestDatabase.environment(database, dir));
    Path file = Files.writeString(dir.resolve("health-token"), token + "\n");
    env.put("HEALTH_TOKEN_FILE", file.toString());
    env.put("OVA_VERSION", "1.2.3");
    env.put("OVA_COMMIT", "0123abc");
    env.putAll(extra);
    return env;
  }

  private record Running(ServeCommand serve, CompletableFuture<Integer> exit) {}

  private Running serve(Map<String, String> environment) throws InterruptedException {
    ServeCommand serve = new ServeCommand(environment);
    CommandLine commandLine = new CommandLine(serve);
    commandLine.setErr(new PrintWriter(err, true));
    CompletableFuture<Integer> exit =
        CompletableFuture.supplyAsync(() -> commandLine.execute("--port", "0"));
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (serve.boundPort() < 0 && System.nanoTime() < deadline && !exit.isDone()) {
      TimeUnit.MILLISECONDS.sleep(20);
    }
    return new Running(serve, exit);
  }

  private static HttpResponse<String> get(Running running, String path, @Nullable String token)
      throws IOException, InterruptedException {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + running.serve().boundPort() + path))
            .timeout(Duration.ofSeconds(10));
    if (token != null) {
      request.header("Authorization", "Bearer " + token);
    }
    return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
  }

  private void stop(Running running) throws Exception {
    running.serve().stop();
    assertThat(running.exit().get(30, TimeUnit.SECONDS)).isZero();
  }

  @Test
  void ac11AHealthTokenVariableStopsTheStart() throws IOException {
    CommandLine commandLine =
        Ova.commandLine(
            environment(TestDatabase.settings(postgres), Map.of("HEALTH_TOKEN", token)));
    commandLine.setErr(new PrintWriter(err, true));

    try (LogCapture logs = new LogCapture()) {
      assertThat(commandLine.execute("serve", "--port", "0")).isEqualTo(2);

      assertThat(LogCapture.fields(logs.single("config.invalid")))
          .containsEntry("setting", "HEALTH_TOKEN");
      assertThat(logs.lines())
          .contains("HEALTH_TOKEN is not supported")
          .contains("HEALTH_TOKEN_FILE")
          .doesNotContain(token);
    }
  }

  @Test
  void ac4WithoutGatewayOrOfcOnlyDbIsListed() throws Exception {
    LogCapture logs = new LogCapture();
    Running running = serve(environment(TestDatabase.settings(postgres), Map.of()));
    try {
      HttpResponse<String> health = get(running, "/health", token);
      assertThat(health.statusCode()).isEqualTo(200);
      JsonNode body = JsonMapper.builder().build().readTree(health.body());
      assertThat(body.path("status").asString()).isEqualTo("up");
      assertThat(body.path("version").asString()).isEqualTo("1.2.3");
      assertThat(body.path("commit").asString()).isEqualTo("0123abc");
      // EC-1
      assertThat(body.path("checks").propertyNames()).containsExactly("db");
      assertThat(get(running, "/readyz", null).statusCode()).isEqualTo(200);
      assertThat(get(running, "/health", null).statusCode()).isEqualTo(401);
    } finally {
      stop(running);
      logs.close();
    }
    // AC-13
    assertThat(logs.lines()).doesNotContain(token);
  }

  @Test
  void ac7Ac8WithGatewayAndOfcAllThreeAreListed() throws Exception {
    String base = "http://127.0.0.1:" + ofc.getAddress().getPort() + "/ofc/";
    Running running =
        serve(
            environment(
                TestDatabase.settings(postgres),
                Map.of(
                    "OVA_OFC_BASE_URL",
                    base,
                    "OVA_FETCH_ALLOWED_HOSTS",
                    "127.0.0.1",
                    "OVA_GATEWAY_ISSUER",
                    "https://gateway.test",
                    "OVA_GATEWAY_AUDIENCE",
                    "off-evaluator",
                    // nothing serves it: the cache stays empty
                    "OVA_GATEWAY_JWKS_URL",
                    "http://127.0.0.1:1/jwks.json")));
    try {
      HttpResponse<String> health = get(running, "/health", token);
      assertThat(health.statusCode()).isEqualTo(200);
      JsonNode body = JsonMapper.builder().build().readTree(health.body());
      assertThat(body.path("checks").propertyNames()).containsExactly("db", "gateway-jwks", "ofc");
      assertThat(body.at("/checks/ofc/status").asString()).isEqualTo("up");
      assertThat(body.at("/checks/gateway-jwks/status").asString()).isEqualTo("down");
      assertThat(body.at("/checks/gateway-jwks/critical").asBoolean()).isFalse();
      assertThat(body.path("status").asString()).isEqualTo("degraded");
      assertThat(get(running, "/readyz", null).statusCode()).isEqualTo(200);
    } finally {
      stop(running);
    }
  }

  @Test
  void ec2WithoutATokenFileTheServerStartsAndHealthIs401() throws Exception {
    Map<String, String> env = environment(TestDatabase.settings(postgres), Map.of());
    env.remove("HEALTH_TOKEN_FILE");
    LogCapture logs = new LogCapture();
    Running running = serve(env);
    try {
      assertThat(get(running, "/livez", null).statusCode()).isEqualTo(200);
      assertThat(get(running, "/health", token).statusCode()).isEqualTo(401);
    } finally {
      stop(running);
      logs.close();
    }
    ILoggingEvent warning = logs.single("serve.warning");
    assertThat(warning.getLevel()).isEqualTo(Level.WARN);
    assertThat(LogCapture.fields(warning))
        .containsEntry("setting", "HEALTH_TOKEN_FILE")
        .containsEntry("problem", "HEALTH_TOKEN_FILE is not set; /health answers 401");
  }

  @Test
  void ec4APendingMigrationKeepsTheOvaNotReady() throws Exception {
    try (Connection c = postgres.getPostgresDatabase().getConnection();
        Statement s = c.createStatement()) {
      s.execute("CREATE DATABASE unmigrated");
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
    DatabaseSettings unmigrated =
        new DatabaseSettings(postgres.getJdbcUrl("postgres", "unmigrated"), "postgres", "unused");
    Running running = serve(environment(unmigrated, Map.of()));
    try {
      assertThat(get(running, "/livez", null).statusCode()).isEqualTo(200);
      assertThat(get(running, "/readyz", null).statusCode()).isEqualTo(503);
      HttpResponse<String> health = get(running, "/health", token);
      assertThat(health.statusCode()).isEqualTo(503);
      assertThat(health.body()).contains("\"error\":\"migration pending\"");

      new DatabaseMigrator().migrate(unmigrated);
      // results are shared for at most 2 seconds
      Thread.sleep(2_100);
      assertThat(get(running, "/readyz", null).statusCode()).isEqualTo(200);
    } finally {
      stop(running);
    }
  }
}
