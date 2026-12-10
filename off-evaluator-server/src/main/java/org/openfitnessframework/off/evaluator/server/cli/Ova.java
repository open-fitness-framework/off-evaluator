package org.openfitnessframework.off.evaluator.server.cli;

import java.io.OutputStream;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;
import picocli.CommandLine;
import picocli.CommandLine.Command;

/** Entry point of the {@code ova} command line. */
@Command(
    name = "ova",
    mixinStandardHelpOptions = true,
    versionProvider = Ova.Version.class,
    description = "OFF Evaluator: keep trust policies and produce fitness decisions.",
    subcommands = {
      ServeCommand.class,
      MigrateCommand.class,
      EvaluateCommand.class,
      PseudonymiseCommand.class
    },
    exitCodeListHeading = "%nExit codes:%n",
    exitCodeList = {
      "0:Success.",
      "1:The command failed (e.g. a migration failed).",
      "2:Invalid usage or configuration.",
      "4:ova evaluate --fail-unless-fit: the result is not FIT."
    })
public final class Ova implements Runnable {

  /**
   * System property naming the console of the log lines: {@code System.out} or {@code System.err}.
   */
  static final String LOG_TARGET = "ova.log.target";

  /** Exit code: the command failed. */
  static final int FAILED = 1;

  /** Exit code: invalid usage or configuration (as picocli's usage errors). */
  static final int INVALID = 2;

  @CommandLine.Spec CommandLine.Model.@org.jspecify.annotations.Nullable CommandSpec spec;

  @Override
  public void run() {
    if (spec != null) {
      spec.commandLine().usage(spec.commandLine().getErr());
    }
  }

  /**
   * Runs the command line.
   *
   * @param args arguments
   */
  public static void main(String[] args) {
    if (args.length > 0 && args[0].equals("evaluate")) {
      // stdout carries the result of ova evaluate; log lines go to stderr (logback.xml)
      System.setProperty(LOG_TARGET, "System.err");
    }
    int code = commandLine(System.getenv(), System.out).execute(args);
    // ova serve returns only after shutdown has begun; exit explicitly only on failure
    if (code != 0) {
      System.exit(code);
    }
  }

  /**
   * Creates the command line with the given environment.
   *
   * @param environment environment variables the commands read their settings from
   * @return the command line
   */
  static CommandLine commandLine(Map<String, String> environment) {
    return commandLine(environment, System.out);
  }

  /**
   * Creates the command line with the given environment and result stream.
   *
   * @param environment environment variables the commands read their settings from
   * @param stdout where {@code ova evaluate} writes its result bytes
   * @return the command line
   */
  public static CommandLine commandLine(Map<String, String> environment, OutputStream stdout) {
    CommandLine.IFactory defaults = CommandLine.defaultFactory();
    CommandLine.IFactory factory =
        new CommandLine.IFactory() {
          @Override
          public <K> K create(Class<K> type) throws Exception {
            if (type == ServeCommand.class) {
              return type.cast(new ServeCommand(environment));
            }
            if (type == MigrateCommand.class) {
              return type.cast(new MigrateCommand(environment));
            }
            if (type == EvaluateCommand.class) {
              return type.cast(
                  new EvaluateCommand(environment, Clock.systemUTC(), UUID::randomUUID, stdout));
            }
            if (type == PseudonymiseCommand.class) {
              return type.cast(new PseudonymiseCommand(environment, UUID::randomUUID));
            }
            return defaults.create(type);
          }
        };
    return new CommandLine(new Ova(), factory);
  }

  /** Version from the JAR manifest. */
  static final class Version implements CommandLine.IVersionProvider {
    @Override
    public String[] getVersion() {
      String version = Ova.class.getPackage().getImplementationVersion();
      return new String[] {"ova " + (version == null ? "development" : version)};
    }
  }
}
