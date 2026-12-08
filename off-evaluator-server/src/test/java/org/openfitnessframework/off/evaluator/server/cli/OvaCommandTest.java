package org.openfitnessframework.off.evaluator.server.cli;

import static org.assertj.core.api.Assertions.assertThat;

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
import org.openfitnessframework.off.evaluator.server.TestDatabase;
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
  void migrateFailsWhenTheDatabaseIsUnreachable() {
    Map<String, String> env = TestDatabase.environment(TestDatabase.unreachable(), dir);

    assertThat(run(env, "migrate")).isEqualTo(1);
    assertThat(err.toString()).startsWith("ova migrate: migration failed: ");
  }

  @Test
  void migrateNamesAMissingSetting() {
    assertThat(run(Map.of(), "migrate")).isEqualTo(2);
    assertThat(err.toString()).contains("ova migrate: OVA_DATABASE_URL is not set");
  }

  @Test
  void serveNamesAMissingSetting() {
    assertThat(run(Map.of(), "serve")).isEqualTo(2);
    assertThat(err.toString()).contains("ova serve: OVA_DATABASE_URL is not set");
  }

  @Test
  void serveRunsUntilStoppedAndAnswersTheProbes() throws Exception {
    ServeCommand serve =
        new ServeCommand(TestDatabase.environment(TestDatabase.settings(postgres), dir));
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
      for (String path : new String[] {"/livez", "/readyz"}) {
        HttpResponse<String> response =
            client.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + serve.boundPort() + path))
                    .timeout(Duration.ofSeconds(10))
                    .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(path).isEqualTo(200);
      }
    } finally {
      serve.stop();
    }
    assertThat(exit.get(30, TimeUnit.SECONDS)).isZero();
    assertThat(err.toString()).contains("ova serve: listening on port ");
  }

  @Test
  void serveFailsWhenThePortIsTaken() throws IOException {
    try (ServerSocket taken = new ServerSocket(0)) {
      int code =
          run(
              TestDatabase.environment(TestDatabase.settings(postgres), dir),
              "serve",
              "--port",
              String.valueOf(taken.getLocalPort()));

      assertThat(code).isEqualTo(1);
      assertThat(err.toString()).contains("could not start on port " + taken.getLocalPort());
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
