package org.openfitnessframework.off.evaluator.server.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.evaluator.db.DatabaseMigrator;
import org.openfitnessframework.off.evaluator.server.LogCapture;
import org.openfitnessframework.off.evaluator.server.MutableClock;
import org.openfitnessframework.off.evaluator.server.TestDatabase;
import org.openfitnessframework.off.evaluator.server.TestGateway;
import picocli.CommandLine;

/** AC-1, AC-2, AC-7: {@code ova serve} with and without the gateway settings. */
class ServeGatewayTest {

  private static EmbeddedPostgres postgres;

  @TempDir Path dir;

  private final StringWriter err = new StringWriter();
  private final LogCapture logs = new LogCapture();

  @org.junit.jupiter.api.AfterEach
  void stopCapturing() {
    logs.close();
  }

  @BeforeAll
  static void startPostgres() throws IOException {
    postgres = EmbeddedPostgres.start();
    new DatabaseMigrator().migrate(TestDatabase.settings(postgres));
  }

  @AfterAll
  static void stopPostgres() throws IOException {
    postgres.close();
  }

  private Map<String, String> environment(Map<String, String> extra) {
    Map<String, String> env =
        new HashMap<>(TestDatabase.environment(TestDatabase.settings(postgres), dir));
    env.putAll(extra);
    return env;
  }

  private int run(Map<String, String> environment) {
    CommandLine commandLine = Ova.commandLine(environment);
    commandLine.setErr(new PrintWriter(err, true));
    return commandLine.execute("serve", "--port", "0");
  }

  @Test
  void someGatewaySettingsStopTheStartWithExitCode2() {
    assertThat(run(environment(Map.of("OVA_GATEWAY_ISSUER", "https://gateway.test")))).isEqualTo(2);
    assertThat(logs.lines())
        .contains("\"event\":\"config.invalid\"")
        .contains("OVA_GATEWAY_AUDIENCE, OVA_GATEWAY_JWKS_URL");
  }

  @Test
  void unusableJwksUrlsAndFetchSettingsStopTheStart() {
    for (Map<String, String> extra :
        List.of(
            Map.of("OVA_GATEWAY_JWKS_URL", "jwks.json"),
            Map.of("OVA_GATEWAY_JWKS_URL", "ftp://gateway.test/jwks.json"),
            Map.of("OVA_GATEWAY_JWKS_URL", "http://gateway.test/jwks.json"),
            Map.of(
                "OVA_GATEWAY_JWKS_URL", "https://gateway.test/jwks.json",
                "OVA_GATEWAY_JWKS_MAX_AGE", "soon"),
            Map.of(
                "OVA_GATEWAY_JWKS_URL",
                "https://gateway.test/jwks.json",
                "OVA_FETCH_CA_FILE",
                dir.resolve("missing.pem").toString()))) {
      Map<String, String> env = new HashMap<>(extra);
      env.put("OVA_GATEWAY_ISSUER", "https://gateway.test");
      env.put("OVA_GATEWAY_AUDIENCE", "off-evaluator");
      assertThat(run(environment(env))).as(extra.toString()).isEqualTo(2);
    }
  }

  // PROJ-6, AC-1, AC-2
  @Test
  void unusableResolverSettingsStopTheStartWithExitCode2() {
    for (Map<String, String> extra :
        List.of(
            Map.of("OVA_OFC_BASE_URL", "https://ofc.example/ofc"),
            Map.of("OVA_OFC_BASE_URL", "http://ofc.example/"),
            Map.of("OVA_FETCH_MIRRORS", "https://m.example/?a=1"),
            Map.of("OVA_FETCH_ID_PREFIXES", "ftp://a.example/"),
            Map.of("OVA_FETCH_TIMEOUT", "0"),
            Map.of("OVA_FETCH_PARALLELISM", "many"),
            Map.of("OVA_RESOLVE_DEADLINE", "-PT1M"),
            Map.of("OVA_FETCH_CACHE_BYTES", "-5"))) {
      CommandLine commandLine = Ova.commandLine(environment(extra));
      try (LogCapture capture = new LogCapture()) {
        assertThat(commandLine.execute("serve", "--port", "0")).as(extra.toString()).isEqualTo(2);
        assertThat(LogCapture.fields(capture.single("config.invalid")))
            .as(extra.toString())
            .containsEntry("setting", extra.keySet().iterator().next());
      }
    }
  }

  @Test
  void servesSignedInCallsOnceTheBackgroundFetchHasTheKeys() throws Exception {
    try (TestGateway gateway = new TestGateway()) {
      Instant now = Instant.now();
      ServeCommand serve =
          new ServeCommand(
              environment(
                  Map.of(
                      "OVA_GATEWAY_ISSUER",
                      TestGateway.ISSUER,
                      "OVA_GATEWAY_AUDIENCE",
                      TestGateway.AUDIENCE,
                      "OVA_GATEWAY_JWKS_URL",
                      gateway.jwksUrl().toString(),
                      "OVA_FETCH_ALLOWED_HOSTS",
                      "127.0.0.1")),
              new MutableClock(now));
      CommandLine commandLine = new CommandLine(serve);
      commandLine.setErr(new PrintWriter(err, true));
      CompletableFuture<Integer> exit =
          CompletableFuture.supplyAsync(() -> commandLine.execute("--port", "0"));
      try {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (serve.boundPort() < 0 && System.nanoTime() < deadline && !exit.isDone()) {
          TimeUnit.MILLISECONDS.sleep(20);
        }
        HttpClient client = HttpClient.newHttpClient();
        String token = gateway.rs256(TestGateway.claims(now, "alice", "org-serve", "ova:evaluate"));
        HttpResponse<String> caller =
            client.send(
                HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + serve.boundPort() + "/v1/caller"))
                    .header("Authorization", "Bearer " + token)
                    .timeout(Duration.ofSeconds(10))
                    .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(caller.statusCode()).isEqualTo(200);
        assertThat(caller.body()).contains("\"organisation\":\"org-serve\"");
        HttpResponse<String> policies =
            client.send(
                HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + serve.boundPort() + "/v1/policies"))
                    .header("Authorization", "Bearer " + token)
                    .timeout(Duration.ofSeconds(10))
                    .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(policies.statusCode()).isEqualTo(200);
        assertThat(gateway.fetches()).isPositive();
      } finally {
        serve.stop();
      }
      assertThat(exit.get(30, TimeUnit.SECONDS)).isZero();
      assertThat(LogCapture.fields(logs.single("serve.started"))).containsEntry("gateway", true);
    }
  }

  @Test
  void withoutAGatewayTheServerStartsAndSaysSo() throws Exception {
    ServeCommand serve =
        new ServeCommand(environment(Map.of("OVA_FETCH_MIRRORS", "https://mirror.example/")));
    CommandLine commandLine = new CommandLine(serve);
    commandLine.setErr(new PrintWriter(err, true));
    CompletableFuture<Integer> exit =
        CompletableFuture.supplyAsync(() -> commandLine.execute("--port", "0"));
    try {
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
      while (serve.boundPort() < 0 && System.nanoTime() < deadline && !exit.isDone()) {
        TimeUnit.MILLISECONDS.sleep(20);
      }
      HttpResponse<String> caller =
          HttpClient.newHttpClient()
              .send(
                  HttpRequest.newBuilder(
                          URI.create("http://127.0.0.1:" + serve.boundPort() + "/v1/caller"))
                      .timeout(Duration.ofSeconds(10))
                      .build(),
                  HttpResponse.BodyHandlers.ofString());
      assertThat(caller.statusCode()).isEqualTo(503);
      assertThat(caller.body()).contains("GATEWAY_NOT_CONFIGURED");
      // PROJ-6: the resolver is built with the settings at start
      assertThat(serve.resolver()).isNotNull();
      assertThat(java.util.Objects.requireNonNull(serve.resolver()).settings().mirrors())
          .hasSize(1);
    } finally {
      serve.stop();
    }
    assertThat(exit.get(30, TimeUnit.SECONDS)).isZero();
    assertThat(LogCapture.fields(logs.single("serve.started"))).containsEntry("gateway", false);
  }
}
