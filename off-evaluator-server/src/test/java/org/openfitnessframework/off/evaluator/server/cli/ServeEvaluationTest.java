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
import java.nio.file.Files;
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
import org.openfitnessframework.off.evaluator.server.Appendix;
import org.openfitnessframework.off.evaluator.server.LogCapture;
import org.openfitnessframework.off.evaluator.server.MutableClock;
import org.openfitnessframework.off.evaluator.server.TestDatabase;
import picocli.CommandLine;

/** PROJ-7, AC-1 to AC-4, AC-7, AC-22, AC-41: evaluation settings at {@code ova serve} start. */
class ServeEvaluationTest {

  private static EmbeddedPostgres postgres;

  @TempDir Path dir;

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

  @Test
  void unusableEvaluationSettingsStopTheStartWithExitCode2() throws IOException {
    Path definitions = Files.createDirectory(dir.resolve("defs"));
    Files.writeString(definitions.resolve("broken.json"), "{\"secret\":1}");
    for (Map<String, String> extra :
        List.of(
            Map.of("OVA_DEFINITIONS_DIR", dir.resolve("missing").toString()),
            Map.of("OVA_DEFINITIONS_DIR", definitions.toString()),
            Map.of("OVA_EVALUATOR_ID", "not a uri"),
            Map.of("OVA_EVALUATION_MAX_BODY_BYTES", "0"),
            Map.of("OVA_EVALUATION_MEMORY_BYTES", "1000"),
            Map.of("OVA_EVALUATION_MAX_BODY_BYTES", "999999999999"))) {
      CommandLine commandLine = Ova.commandLine(environment(extra));
      try (LogCapture logs = new LogCapture()) {
        assertThat(commandLine.execute("serve", "--port", "0")).as(extra.toString()).isEqualTo(2);
        assertThat(LogCapture.fields(logs.single("config.invalid")))
            .as(extra.toString())
            .containsEntry("setting", extra.keySet().iterator().next());
        assertThat(logs.lines()).as(extra.toString()).doesNotContain("secret");
      }
    }
  }

  @Test
  void readsTheDefinitionsOnceAndListsThem() throws Exception {
    Appendix appendix = new Appendix();
    Path definitions = Files.createDirectory(dir.resolve("defs"));
    Files.write(definitions.resolve("completeness.json"), appendix.completeness);
    Files.write(definitions.resolve("conformity.json"), appendix.conformity);
    StringWriter err = new StringWriter();
    LogCapture logs = new LogCapture();
    ServeCommand serve =
        new ServeCommand(
            environment(Map.of("OVA_DEFINITIONS_DIR", definitions.toString())),
            new MutableClock(Instant.now()));
    CommandLine commandLine = new CommandLine(serve);
    commandLine.setErr(new PrintWriter(err, true));
    CompletableFuture<Integer> exit =
        CompletableFuture.supplyAsync(() -> commandLine.execute("--port", "0"));
    try {
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
      while (serve.boundPort() < 0 && System.nanoTime() < deadline && !exit.isDone()) {
        TimeUnit.MILLISECONDS.sleep(20);
      }
      // a change after the start has no effect (AC-4)
      Files.delete(definitions.resolve("conformity.json"));
      HttpResponse<String> listing =
          HttpClient.newHttpClient()
              .send(
                  HttpRequest.newBuilder(
                          URI.create(
                              "http://127.0.0.1:"
                                  + serve.boundPort()
                                  + "/v1/definitions/supported"))
                      .timeout(Duration.ofSeconds(10))
                      .build(),
                  HttpResponse.BodyHandlers.ofString());
      assertThat(listing.statusCode()).isEqualTo(200);
      assertThat(listing.body()).contains("\"plugin\"").contains("\"generic-only\"");
    } finally {
      serve.stop();
      logs.close();
    }
    assertThat(exit.get(30, TimeUnit.SECONDS)).isZero();
    assertThat(LogCapture.fields(logs.single("serve.started")))
        .containsEntry("definitions", 2)
        .containsEntry("pluginDefinitions", 1L);
  }

  @Test
  void withoutAFolderNoDefinitionIsSupported() throws Exception {
    StringWriter err = new StringWriter();
    LogCapture logs = new LogCapture();
    ServeCommand serve = new ServeCommand(environment(Map.of()), new MutableClock(Instant.now()));
    CommandLine commandLine = new CommandLine(serve);
    commandLine.setErr(new PrintWriter(err, true));
    CompletableFuture<Integer> exit =
        CompletableFuture.supplyAsync(() -> commandLine.execute("--port", "0"));
    try {
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
      while (serve.boundPort() < 0 && System.nanoTime() < deadline && !exit.isDone()) {
        TimeUnit.MILLISECONDS.sleep(20);
      }
    } finally {
      serve.stop();
      logs.close();
    }
    assertThat(exit.get(30, TimeUnit.SECONDS)).isZero();
    assertThat(LogCapture.fields(logs.single("serve.started")))
        .containsEntry("definitions", 0)
        .containsEntry("pluginDefinitions", 0L);
  }
}
