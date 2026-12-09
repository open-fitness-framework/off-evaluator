package org.openfitnessframework.off.evaluator.server.cli;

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
    subcommands = {ServeCommand.class, MigrateCommand.class, PseudonymiseCommand.class},
    exitCodeListHeading = "%nExit codes:%n",
    exitCodeList = {
      "0:Success.",
      "1:The command failed (e.g. a migration failed).",
      "2:Invalid usage or configuration."
    })
public final class Ova implements Runnable {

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
    int code = commandLine(System.getenv()).execute(args);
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
