package org.openfitnessframework.off.evaluator.server.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.evaluator.server.TestDatabase;

/**
 * AC-2 through the real entry point: {@code Ova.main} in a child JVM with the production Logback
 * configuration. {@code ova migrate} and {@code ova pseudonymise} write their JSON lines on stderr
 * and only their results on stdout.
 */
class EntryPointStreamsTest {

  private static EmbeddedPostgres postgres;

  @TempDir Path dir;

  @BeforeAll
  static void startPostgres() throws IOException {
    postgres = EmbeddedPostgres.start();
  }

  @AfterAll
  static void stopPostgres() throws IOException {
    postgres.close();
  }

  private record Result(int exit, List<String> stdout, List<String> stderr) {}

  private Result run(Map<String, String> environment, String... args) throws Exception {
    Path logback =
        Paths.get(
            Objects.requireNonNull(getClass().getClassLoader().getResource("logback.xml")).toURI());
    List<String> command = new ArrayList<>();
    command.add(Paths.get(System.getProperty("java.home"), "bin", "java").toString());
    command.add("-cp");
    command.add(System.getProperty("java.class.path"));
    // the production configuration, not logback-test.xml from the test classpath
    command.add("-Dlogback.configurationFile=" + logback);
    command.add(Ova.class.getName());
    command.addAll(List.of(args));
    Path out = dir.resolve("out-" + System.nanoTime());
    Path err = dir.resolve("err-" + System.nanoTime());
    ProcessBuilder builder =
        new ProcessBuilder(command).redirectOutput(out.toFile()).redirectError(err.toFile());
    builder.environment().keySet().removeIf(name -> name.startsWith("OVA_"));
    builder.environment().putAll(environment);
    Process process = builder.start();
    assertThat(process.waitFor(120, TimeUnit.SECONDS)).isTrue();
    return new Result(
        process.exitValue(),
        Files.readAllLines(out, StandardCharsets.UTF_8),
        Files.readAllLines(err, StandardCharsets.UTF_8));
  }

  private static boolean isJsonLine(String line) {
    return line.startsWith("{\"ts\":") && line.endsWith("}");
  }

  @Test
  void migrateWritesItsResultOnStdoutAndItsLogLinesOnStderr() throws Exception {
    Map<String, String> env = TestDatabase.environment(TestDatabase.settings(postgres), dir);

    Result result = run(env, "migrate");

    assertThat(result.exit()).isZero();
    assertThat(result.stdout()).singleElement().asString().startsWith("Applied ");
    assertThat(result.stderr()).isNotEmpty().allMatch(EntryPointStreamsTest::isJsonLine);
    assertThat(result.stderr()).anyMatch(line -> line.contains("\"event\":\"migrate.completed\""));
  }

  @Test
  void migrateFailureIsLoggedOnStderr() throws Exception {
    Map<String, String> env = TestDatabase.environment(TestDatabase.unreachable(), dir);

    Result result = run(env, "migrate");

    assertThat(result.exit()).isEqualTo(Ova.FAILED);
    assertThat(result.stdout()).isEmpty();
    assertThat(result.stderr()).anyMatch(line -> line.contains("\"event\":\"migrate.failed\""));
  }

  @Test
  void pseudonymiseWritesItsResultOnStdoutAndItsLogLinesOnStderr() throws Exception {
    Map<String, String> env = TestDatabase.environment(TestDatabase.settings(postgres), dir);
    assertThat(run(env, "migrate").exit()).isZero();

    Result result = run(env, "pseudonymise", "--sub", "nobody-1");

    assertThat(result.exit()).isZero();
    assertThat(result.stdout())
        .containsExactly("No change record carries this sub; nothing changed.");
    assertThat(result.stderr()).isNotEmpty().allMatch(EntryPointStreamsTest::isJsonLine);
    assertThat(result.stderr())
        .anyMatch(line -> line.contains("\"event\":\"pseudonymise.completed\""))
        .noneMatch(line -> line.contains("nobody-1"));
  }

  @Test
  void anInvalidLevelIsLoggedOnStderr() throws Exception {
    for (List<String> args : List.of(List.of("migrate"), List.of("pseudonymise", "--sub", "x"))) {
      Result result = run(Map.of("OVA_LOG_LEVEL", "verbose"), args.toArray(String[]::new));
      assertThat(result.exit()).as(args.toString()).isEqualTo(Ova.INVALID);
      assertThat(result.stdout()).as(args.toString()).isEmpty();
      assertThat(result.stderr())
          .as(args.toString())
          .singleElement()
          .asString()
          .contains("\"event\":\"config.invalid\"")
          .contains("OVA_LOG_LEVEL");
    }
  }
}
