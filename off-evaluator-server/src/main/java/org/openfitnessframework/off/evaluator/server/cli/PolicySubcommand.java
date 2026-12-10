package org.openfitnessframework.off.evaluator.server.cli;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.evaluator.server.config.ConfigurationException;
import picocli.CommandLine;
import tools.jackson.databind.JsonNode;

/**
 * Common part of the {@code ova policy} commands (PROJ-15, AC-1): results on stdout, messages on
 * stderr prefixed with the command, usage errors exit 2. No message quotes file content or a token.
 */
abstract class PolicySubcommand implements Callable<Integer> {

  /** Exit code: the OVA could not be reached, or did not answer as the API. */
  static final int UNREACHABLE = 3;

  final Map<String, String> environment;
  private final OutputStream stdout;

  @CommandLine.Spec CommandLine.Model.@Nullable CommandSpec spec;

  private @Nullable PrintWriter err;

  PolicySubcommand(Map<String, String> environment, OutputStream stdout) {
    this.environment = Map.copyOf(environment);
    this.stdout = Objects.requireNonNull(stdout, "stdout");
  }

  /** The prefix of messages, e.g. {@code ova policy validate}. */
  abstract String name();

  /** Runs the command; throws {@link UsageException} for a usage error. */
  abstract int execute() throws IOException;

  @Override
  public final Integer call() {
    try {
      return execute();
    } catch (UsageException | ConfigurationException e) {
      message(e.getMessage());
      return Ova.INVALID;
    } catch (RuntimeException | IOException e) {
      // the class only: a message could quote content
      message("internal error: " + e.getClass().getName());
      return Ova.FAILED;
    } finally {
      err().flush();
    }
  }

  /** A message on stderr, prefixed with the command. */
  final void message(@Nullable String text) {
    err().println(name() + ": " + text);
  }

  /** Text on stderr as it is (e.g. indented lines below a message). */
  final void messageLines(String text) {
    err().print(text);
  }

  final PrintWriter err() {
    PrintWriter writer = err;
    if (writer == null) {
      writer =
          spec == null
              ? new PrintWriter(new OutputStreamWriter(System.err, StandardCharsets.UTF_8), true)
              : spec.commandLine().getErr();
      err = writer;
    }
    return writer;
  }

  /** Text on stdout. */
  final void print(String text) throws IOException {
    stdout.write(text.getBytes(StandardCharsets.UTF_8));
    stdout.flush();
  }

  /** One line of JSON on stdout. */
  final void printJson(JsonNode json) throws IOException {
    stdout.write(CliJson.line(json));
    stdout.flush();
  }

  /**
   * Reads a file; with a limit, at most one byte more than it.
   *
   * @param file the file
   * @param label how messages name it, e.g. {@code --request request.json}
   * @param limit the most bytes needed, or -1 for all
   * @return the bytes
   * @throws UsageException if the file is missing or cannot be read
   */
  static byte[] read(Path file, String label, int limit) {
    if (!Files.isRegularFile(file)) {
      throw new UsageException(label + ": not a readable file");
    }
    try (InputStream in = Files.newInputStream(file)) {
      return limit < 0 ? in.readAllBytes() : in.readNBytes(limit + 1);
    } catch (IOException | SecurityException e) {
      throw new UsageException(label + ": cannot be read");
    }
  }

  /** Checks that a file can be read, before anything is done. */
  static void readable(Path file, String label) {
    if (!Files.isRegularFile(file) || !Files.isReadable(file)) {
      throw new UsageException(label + ": not a readable file");
    }
  }
}
