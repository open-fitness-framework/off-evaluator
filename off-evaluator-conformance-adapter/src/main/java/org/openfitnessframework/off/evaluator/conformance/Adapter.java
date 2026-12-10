package org.openfitnessframework.off.evaluator.conformance;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Model.OptionSpec;
import picocli.CommandLine.ParameterException;
import picocli.CommandLine.ParseResult;

/**
 * Parses the command line, runs one command and writes its result (AC-15, AC-20, AC-21). Uses
 * picocli's programmatic model: no {@code @}-files, no help or version options (they would print to
 * stdout).
 */
final class Adapter {

  /** A result was written. */
  static final int EXIT_OK = 0;

  /** Usage error or invalid case content. */
  static final int EXIT_USAGE = 2;

  /** Internal error. */
  static final int EXIT_INTERNAL = 3;

  static final String INFO = "info";
  static final String EVALUATE = "evaluate";

  static final String USAGE =
      "usage: off-evaluator-conformance-adapter info --out <file>"
          + System.lineSeparator()
          + "       off-evaluator-conformance-adapter evaluate --case <dir> --out <file>";

  private static final String NAME = "off-evaluator-conformance-adapter";

  private final PrintStream err;

  Adapter(PrintStream err) {
    this.err = err;
  }

  int run(String[] args) {
    ParseResult command;
    try {
      command = parse(args);
    } catch (ParameterException e) {
      err.println(NAME + ": usage error: " + e.getMessage());
      err.println(USAGE);
      return EXIT_USAGE;
    }
    String name = command.commandSpec().name();
    Path out = null;
    boolean writing = false;
    try {
      out = outPath(command.matchedOptionValue("--out", ""));
      byte[] result =
          name.equals(INFO)
              ? AdapterInfo.json()
              : CaseEvaluation.run(
                  CaseDirectory.open(casePath(command.matchedOptionValue("--case", ""))));
      // only a file this run opened (and so truncated) is removed after a failure
      OutputStream stream = Files.newOutputStream(out);
      writing = true;
      try (stream) {
        stream.write(result);
      }
      return EXIT_OK;
    } catch (CaseException e) {
      err.println(NAME + " " + name + ": " + e.getMessage());
      return EXIT_USAGE;
    } catch (IOException | RuntimeException | Error e) {
      // the class only: a message could quote case content
      err.println(NAME + " " + name + ": internal error: " + e.getClass().getName());
      if (writing) {
        delete(out);
      }
      return EXIT_INTERNAL;
    }
  }

  /** The matched command; throws for every usage error. */
  private static ParseResult parse(String[] args) {
    CommandSpec root = CommandSpec.create().name(NAME);
    root.addSubcommand(INFO, new CommandLine(command(INFO, false)));
    root.addSubcommand(EVALUATE, new CommandLine(command(EVALUATE, true)));
    CommandLine line = new CommandLine(root);
    line.setExpandAtFiles(false);
    line.setUnmatchedArgumentsAllowed(false);
    line.setOverwrittenOptionsAllowed(false);
    line.setPosixClusteredShortOptionsAllowed(false);
    line.setAbbreviatedOptionsAllowed(false);
    line.setAbbreviatedSubcommandsAllowed(false);
    PrintWriter sink = new PrintWriter(PrintWriter.nullWriter());
    line.setOut(sink);
    line.setErr(sink);
    ParseResult parsed = line.parseArgs(args);
    ParseResult sub = parsed.subcommand();
    if (sub == null) {
      throw new ParameterException(line, "missing command");
    }
    return sub;
  }

  private static CommandSpec command(String name, boolean withCase) {
    CommandSpec spec = CommandSpec.create().name(name);
    if (withCase) {
      spec.addOption(
          OptionSpec.builder("--case")
              .paramLabel("<dir>")
              .type(String.class)
              .arity("1")
              .required(true)
              .build());
    }
    spec.addOption(
        OptionSpec.builder("--out")
            .paramLabel("<file>")
            .type(String.class)
            .arity("1")
            .required(true)
            .build());
    return spec;
  }

  private static Path casePath(String value) {
    Path dir = path(value, "--case");
    if (!Files.isDirectory(dir)) {
      throw new CaseException("the case directory does not exist: " + value);
    }
    return dir;
  }

  /** The parent directory must exist; an existing directory is not a file. */
  private static Path outPath(String value) {
    Path out = path(value, "--out").toAbsolutePath();
    Path parent = out.getParent();
    if (parent == null || !Files.isDirectory(parent)) {
      throw new CaseException("the directory of --out does not exist: " + value);
    }
    if (Files.isDirectory(out)) {
      throw new CaseException("--out is a directory: " + value);
    }
    return out;
  }

  private static Path path(String value, String option) {
    if (value.isEmpty()) {
      throw new CaseException(option + " is empty");
    }
    try {
      return Path.of(value);
    } catch (InvalidPathException e) {
      throw new CaseException(option + " is not a valid path");
    }
  }

  private void delete(@Nullable Path out) {
    if (out == null) {
      return;
    }
    try {
      Files.deleteIfExists(out);
    } catch (IOException e) {
      err.println(NAME + ": could not remove " + out);
    }
  }
}
