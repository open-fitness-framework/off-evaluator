package org.openfitnessframework.off.evaluator.server.cli;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.evaluator.server.LogCapture;
import org.openfitnessframework.off.evaluator.server.TestDatabase;
import org.slf4j.LoggerFactory;
import picocli.CommandLine;

class OvaCommandTest {

  private static EmbeddedPostgres postgres;

  @TempDir Path dir;

  private final StringWriter out = new StringWriter();
  private final StringWriter err = new StringWriter();

  @BeforeAll
  static void startPostgres() throws IOException {
    postgres = EmbeddedPostgres.start();
  }

  @AfterAll
  static void stopPostgres() throws IOException {
    postgres.close();
  }

  private int run(Map<String, String> environment, String... args) {
    CommandLine commandLine = Ova.commandLine(environment);
    commandLine.setOut(new PrintWriter(out, true));
    commandLine.setErr(new PrintWriter(err, true));
    return commandLine.execute(args);
  }

  @Test
  void migrateAppliesTheMigrationsAndIsIdempotent() {
    Map<String, String> env = TestDatabase.environment(TestDatabase.settings(postgres), dir);

    assertThat(run(env, "migrate")).isZero();
    assertThat(run(env, "migrate")).isZero();
    assertThat(out.toString()).contains("Applied 0 migration(s)");
  }

  @Test
  void migrateLogsItsResultAsAnEvent() {
    Map<String, String> env = TestDatabase.environment(TestDatabase.settings(postgres), dir);
    try (LogCapture logs = new LogCapture()) {
      assertThat(run(env, "migrate")).isZero();

      assertThat(LogCapture.fields(logs.single("migrate.completed")))
          .containsKeys("migrationsApplied", "schemaVersion");
      assertThat(err.toString()).isEmpty();
    }
  }

  @Test
  void migrateFailsWhenTheDatabaseIsUnreachable() {
    Map<String, String> env = TestDatabase.environment(TestDatabase.unreachable(), dir);
    try (LogCapture logs = new LogCapture()) {
      assertThat(run(env, "migrate")).isEqualTo(1);

      ILoggingEvent failed = logs.single("migrate.failed");
      assertThat(failed.getLevel()).isEqualTo(Level.ERROR);
      assertThat(failed.getThrowableProxy()).isNotNull();
      assertThat(out.toString()).isEmpty();
    }
  }

  @Test
  void migrateNamesAMissingSetting() {
    try (LogCapture logs = new LogCapture()) {
      assertThat(run(Map.of(), "migrate")).isEqualTo(2);

      assertThat(LogCapture.fields(logs.single("config.invalid")))
          .containsEntry("command", "migrate")
          .containsEntry("setting", "OVA_DATABASE_URL")
          .containsEntry("problem", "OVA_DATABASE_URL is not set");
    }
  }

  @Test
  void serveNamesAMissingSetting() {
    try (LogCapture logs = new LogCapture()) {
      assertThat(run(Map.of(), "serve")).isEqualTo(2);

      assertThat(LogCapture.fields(logs.single("config.invalid")))
          .containsEntry("command", "serve")
          .containsEntry("setting", "OVA_DATABASE_URL");
      assertThat(err.toString()).isEmpty();
    }
  }

  @Test
  void anInvalidLogLevelStopsEveryCommandWithExitCode2() {
    for (String command : new String[] {"serve", "migrate", "pseudonymise"}) {
      try (LogCapture logs = new LogCapture()) {
        String[] args =
            command.equals("pseudonymise")
                ? new String[] {command, "--sub", "x"}
                : new String[] {command};
        assertThat(run(Map.of("OVA_LOG_LEVEL", "TRACE"), args)).as(command).isEqualTo(2);

        ILoggingEvent invalid = logs.single("config.invalid");
        assertThat(invalid.getLevel()).isEqualTo(Level.ERROR);
        assertThat(LogCapture.fields(invalid))
            .containsEntry("command", command)
            .containsEntry("setting", "OVA_LOG_LEVEL");
      }
    }
    assertThat(run(Map.of("OVA_LOG_LEVEL", "info"), "policy", "validate", "x.json")).isEqualTo(2);
    assertThat(err.toString()).contains("ova policy: OVA_LOG_LEVEL must be one of");
  }

  @Test
  void theLogLevelHidesLowerLevels() {
    ch.qos.logback.classic.Logger root =
        (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    Level before = root.getLevel();
    try (LogCapture logs = new LogCapture()) {
      assertThat(run(Map.of("OVA_LOG_LEVEL", "ERROR"), "migrate")).isEqualTo(2);
      assertThat(root.getLevel()).isEqualTo(Level.ERROR);
      LoggerFactory.getLogger(ServeCommand.class).atWarn().setMessage("serve.stopping").log();
      assertThat(logs.names()).containsExactly("config.invalid");
    } finally {
      root.setLevel(before);
    }
  }

  @Test
  void serveRefusesInvalidMetricsSettings() {
    Map<String, String> base = TestDatabase.environment(TestDatabase.settings(postgres), dir);
    Map<String, String> cases =
        Map.of(
            "OVA_METRICS_ENABLED=yes", "OVA_METRICS_ENABLED",
            "OVA_METRICS_PORT=0", "OVA_METRICS_PORT",
            "OVA_METRICS_PORT=65536", "OVA_METRICS_PORT",
            "OVA_METRICS_PORT=9x", "OVA_METRICS_PORT",
            "OVA_METRICS_PORT=8080", "OVA_METRICS_PORT");
    cases.forEach((setting, named) -> {
      Map<String, String> env = new java.util.HashMap<>(base);
      env.put("OVA_METRICS_ENABLED", "true");
      String[] pair = setting.split("=", 2);
      env.put(pair[0], pair[1]);
      try (LogCapture logs = new LogCapture()) {
        assertThat(run(env, "serve", "--port", "8080")).as(setting).isEqualTo(2);
        assertThat(LogCapture.fields(logs.single("config.invalid")))
            .as(setting)
            .containsEntry("setting", named);
      }
    });
  }

  @Test
  void serveFailsWhenTheManagementPortIsTaken() throws IOException {
    Map<String, String> env =
        new java.util.HashMap<>(TestDatabase.environment(TestDatabase.settings(postgres), dir));
    try (ServerSocket taken = new ServerSocket(0);
        LogCapture logs = new LogCapture()) {
      env.put("OVA_METRICS_ENABLED", "true");
      env.put("OVA_METRICS_PORT", String.valueOf(taken.getLocalPort()));

      assertThat(run(env, "serve", "--port", "0")).isEqualTo(1);

      assertThat(LogCapture.fields(logs.single("serve.start-failed")))
          .containsEntry("listener", "management")
          .containsEntry("setting", "OVA_METRICS_PORT")
          .containsEntry("port", taken.getLocalPort());
      assertThat(logs.events("serve.started")).isEmpty();
    }
  }

  @Test
  void serveRunsUntilStoppedAndAnswersTheProbes() throws Exception {
    ServeCommand serve =
        new ServeCommand(TestDatabase.environment(TestDatabase.settings(postgres), dir));
    CommandLine commandLine = new CommandLine(serve);
    commandLine.setErr(new PrintWriter(err, true));
    LogCapture logs = new LogCapture();
    CompletableFuture<Integer> exit =
        CompletableFuture.supplyAsync(() -> commandLine.execute("--port", "0"));
    int port;
    try {
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
      while (serve.boundPort() < 0 && System.nanoTime() < deadline && !exit.isDone()) {
        TimeUnit.MILLISECONDS.sleep(20);
      }
      HttpClient client = HttpClient.newHttpClient();
      for (String path : new String[] {"/livez", "/readyz"}) {
        HttpResponse<String> response =
            client.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + serve.boundPort() + path))
                    .timeout(Duration.ofSeconds(10))
                    .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(path).isEqualTo(200);
      }
      port = serve.boundPort();
    } finally {
      serve.stop();
      logs.close();
    }
    assertThat(exit.get(30, TimeUnit.SECONDS)).isZero();
    assertThat(LogCapture.fields(logs.single("serve.started")))
        .containsEntry("apiPort", port)
        .containsEntry("metricsPort", null)
        .containsEntry("gateway", false)
        .containsKeys("version", "commit", "definitions", "pluginDefinitions");
    assertThat(logs.names()).contains("serve.stopping");
    assertThat(err.toString()).isEmpty();
    assertThat(serve.metricsPort()).isEqualTo(-1);
  }

  @Test
  void serveFailsWhenThePortIsTaken() throws IOException {
    try (ServerSocket taken = new ServerSocket(0);
        LogCapture logs = new LogCapture()) {
      int code =
          run(
              TestDatabase.environment(TestDatabase.settings(postgres), dir),
              "serve",
              "--port",
              String.valueOf(taken.getLocalPort()));

      assertThat(code).isEqualTo(1);
      assertThat(LogCapture.fields(logs.single("serve.start-failed")))
          .containsEntry("listener", "api")
          .containsEntry("port", taken.getLocalPort());
    }
  }

  @Test
  void withoutCommandShowsTheUsageWithExitCodes() {
    assertThat(run(Map.of())).isZero();
    assertThat(err.toString()).contains("Usage: ova", "serve", "migrate", "Exit codes:");
  }

  @Test
  void showsTheVersion() {
    assertThat(run(Map.of(), "--version")).isZero();
    assertThat(out.toString()).startsWith("ova ");
  }
}
