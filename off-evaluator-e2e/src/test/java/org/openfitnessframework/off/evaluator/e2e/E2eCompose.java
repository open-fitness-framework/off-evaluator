package org.openfitnessframework.off.evaluator.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * Looks at the OVA container of {@code deploy/compose.test.yml} through the Docker CLI on the CI
 * runner. {@code E2E_NO_DOCKER=1} skips these checks for a run against an OVA outside Docker.
 */
final class E2eCompose {

  private E2eCompose() {}

  /** The OVA container was not killed for memory and logged no {@code OutOfMemoryError}. */
  static void assertNoOutOfMemory() throws IOException, InterruptedException {
    if ("1".equals(System.getenv("E2E_NO_DOCKER"))) {
      return;
    }
    String container = compose("ps", "-q", "ova").strip();
    assertThat(container).as("the OVA container is running").isNotEmpty();
    String state =
        run(List.of(
                "docker",
                "inspect",
                "--format",
                "{{.State.Status}} {{.State.OOMKilled}} {{.RestartCount}}",
                container))
            .strip();
    assertThat(state).isEqualTo("running false 0");
    assertThat(compose("logs", "--no-color", "ova")).doesNotContain("OutOfMemoryError");
  }

  private static String compose(String... args) throws IOException, InterruptedException {
    List<String> command = new ArrayList<>();
    command.addAll(
        List.of(
            "docker",
            "compose",
            "-p",
            Objects.requireNonNullElse(System.getenv("E2E_COMPOSE_PROJECT"), "factory-test"),
            "-f",
            Objects.requireNonNullElse(
                System.getenv("E2E_COMPOSE_FILE"), "../deploy/compose.test.yml")));
    command.addAll(List.of(args));
    return run(command);
  }

  private static String run(List<String> command) throws IOException, InterruptedException {
    Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
    byte[] output = process.getInputStream().readAllBytes();
    assertThat(process.waitFor(120, TimeUnit.SECONDS)).as(command.toString()).isTrue();
    String text = new String(output, StandardCharsets.UTF_8);
    assertThat(process.exitValue()).as(command + ": " + text).isZero();
    return text;
  }
}
