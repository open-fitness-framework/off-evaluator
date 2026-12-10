package org.openfitnessframework.off.evaluator.conformance;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

/**
 * Entry point of the conformance adapter (PROJ-9, AC-15): {@code info --out <file>} and {@code
 * evaluate --case <dir> --out <file>} of off-conformance's adapter protocol v1. The result is
 * written only to {@code --out}; stdout stays empty and diagnostics go to stderr. Exit codes:
 * {@code 0} a result was written, {@code 2} usage error or invalid case content, {@code 3} internal
 * error.
 */
public final class Main {

  private static final String SLF4J_VERBOSITY = "slf4j.internal.verbosity";

  private Main() {}

  /**
   * Runs the adapter and exits with its exit code.
   *
   * @param args command-line arguments
   */
  public static void main(String[] args) {
    // the JSON Schema library logs through SLF4J; the adapter ships no provider, and SLF4J's
    // notice about that would be noise on stderr in every run
    if (System.getProperty(SLF4J_VERBOSITY) == null) {
      System.setProperty(SLF4J_VERBOSITY, "ERROR");
    }
    System.exit(new Adapter(new PrintStream(System.err, true, StandardCharsets.UTF_8)).run(args));
  }
}
