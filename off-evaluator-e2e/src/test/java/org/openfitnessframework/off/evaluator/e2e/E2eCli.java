package org.openfitnessframework.off.evaluator.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;

/**
 * Runs the {@code ova} command line for the E2E tests (PROJ-15): from the image under test ({@code
 * IMAGE}, as in CI) with the given folder mounted as its working directory and the host network, so
 * that {@code BASE_URL} on {@code localhost} is reached as on the runner; or, for a local run, from
 * the runnable JAR in {@code E2E_OVA_JAR}. Files are passed by their names in the folder.
 */
final class E2eCli {

  private E2eCli() {}

  /**
   * The outcome of a run.
   *
   * @param exit the exit code
   * @param stdout what it wrote to stdout
   * @param stderr what it wrote to stderr
   */
  record Run(int exit, String stdout, String stderr) {}

  /**
   * Runs {@code ova} with the given arguments in the folder.
   *
   * @param folder the working directory; every file argument is a name in it
   * @param environment variables for the command, e.g. {@code OVA_API_URL}
   * @param args the arguments, e.g. {@code policy publish policy.json}
   * @return the outcome
   */
  static Run ova(Path folder, Map<String, String> environment, String... args) throws Exception {
    List<String> command = new ArrayList<>();
    String jar = blankToNull(System.getenv("E2E_OVA_JAR"));
    String image = blankToNull(System.getenv("IMAGE"));
    if (jar != null) {
      command.addAll(List.of("java", "-jar", Path.of(jar).toAbsolutePath().toString()));
    } else {
      assertThat(image).as("IMAGE (the image under test) or E2E_OVA_JAR").isNotNull();
      command.addAll(
          List.of(
              "docker",
              "run",
              "--rm",
              "--network",
              "host",
              "--user",
              id("-u") + ":" + id("-g"),
              "-v",
              folder.toAbsolutePath() + ":/work",
              "-w",
              "/work"));
      for (String name : environment.keySet()) {
        // the values come from the process environment below, never from the command line
        command.addAll(List.of("-e", name));
      }
      command.add(image);
    }
    command.addAll(List.of(args));
    ProcessBuilder builder = new ProcessBuilder(command).directory(folder.toFile());
    builder.environment().keySet().removeIf(k -> k.startsWith("OVA_"));
    builder.environment().putAll(environment);
    Process process = builder.start();
    process.getOutputStream().close();
    CompletableFuture<String> stdout = read(process.getInputStream());
    CompletableFuture<String> stderr = read(process.getErrorStream());
    if (!process.waitFor(180, TimeUnit.SECONDS)) {
      process.destroyForcibly();
      throw new IllegalStateException("ova " + String.join(" ", args) + " did not finish");
    }
    return new Run(process.exitValue(), stdout.get(), stderr.get());
  }

  private static CompletableFuture<String> read(InputStream in) {
    return CompletableFuture.supplyAsync(() -> {
      try (in) {
        return new String(in.readAllBytes(), StandardCharsets.UTF_8);
      } catch (IOException e) {
        return "";
      }
    });
  }

  private static String id(String flag) throws Exception {
    Process process = new ProcessBuilder("id", flag).start();
    String value = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertThat(process.waitFor(10, TimeUnit.SECONDS)).isTrue();
    return value.strip();
  }

  private static @Nullable String blankToNull(@Nullable String value) {
    return value == null || value.isBlank() ? null : value;
  }
}
