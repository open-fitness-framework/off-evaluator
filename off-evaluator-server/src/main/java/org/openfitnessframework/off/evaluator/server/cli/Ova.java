package org.openfitnessframework.off.evaluator.server.cli;

import java.io.OutputStream;
import java.time.Clock;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.openfitnessframework.off.evaluator.server.logging.CommandConsoleAppender;
import org.openfitnessframework.off.evaluator.server.logging.LogSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
      BuildAndEvaluateCommand.class,
      PolicyCommand.class,
      PseudonymiseCommand.class
    },
    exitCodeListHeading = "%nExit codes:%n",
    exitCodeList = {
      "0:Success.",
      "1:The command failed (e.g. a migration failed), or ova build-and-evaluate refused the"
          + " build.",
      "2:Invalid usage or configuration.",
      "3:A service (the OVA or the OFC) could not be reached.",
      "4:ova evaluate and ova build-and-evaluate --fail-unless-fit: the result is not FIT."
    })
public final class Ova implements Runnable {

  /**
   * System property naming the console of the log lines: {@code System.out} or {@code System.err}.
   */
  static final String LOG_TARGET = CommandConsoleAppender.TARGET;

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
    if (args.length == 0 || !args[0].equals("serve")) {
      // only ova serve logs on stdout; every other command's stdout carries its results
      System.setProperty(LOG_TARGET, "System.err");
    }
    int code = commandLine(System.getenv(), System.out, LogSettings::flush).execute(args);
    // ova serve returns only after shutdown has begun, and flushes its log lines itself
    if (args.length == 0 || !args[0].equals("serve") || code != 0) {
      LogSettings.flush();
    }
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
   * @param stdout where {@code ova evaluate} and {@code ova policy} write their results
   * @return the command line
   */
  public static CommandLine commandLine(Map<String, String> environment, OutputStream stdout) {
    return commandLine(environment, stdout, () -> {});
  }

  /**
   * Creates the command line; {@code OVA_LOG_LEVEL} is checked and applied before any command runs
   * (PROJ-13, AC-4).
   *
   * @param environment environment variables the commands read their settings from
   * @param stdout where {@code ova evaluate} and {@code ova policy} write their results
   * @param afterServe runs when {@code ova serve} has stopped, e.g. to write queued log lines
   * @return the command line
   */
  static CommandLine commandLine(
      Map<String, String> environment, OutputStream stdout, Runnable afterServe) {
    CommandLine.IFactory defaults = CommandLine.defaultFactory();
    CommandLine.IFactory factory =
        new CommandLine.IFactory() {
          @Override
          public <K> K create(Class<K> type) throws Exception {
            if (type == ServeCommand.class) {
              return type.cast(
                  new ServeCommand(environment, Clock.systemUTC(), UUID::randomUUID, afterServe));
            }
            if (type == MigrateCommand.class) {
              return type.cast(new MigrateCommand(environment));
            }
            if (type == EvaluateCommand.class) {
              return type.cast(
                  new EvaluateCommand(environment, Clock.systemUTC(), UUID::randomUUID, stdout));
            }
            if (type == BuildAndEvaluateCommand.class) {
              return type.cast(
                  new BuildAndEvaluateCommand(
                      environment, Clock.systemUTC(), UUID::randomUUID, stdout));
            }
            if (type == PolicyValidateCommand.class) {
              return type.cast(new PolicyValidateCommand(environment, stdout));
            }
            if (type == PolicyDiffCommand.class) {
              return type.cast(new PolicyDiffCommand(environment, stdout));
            }
            if (type == PolicyDraftCommand.class) {
              return type.cast(new PolicyDraftCommand(environment, stdout, ApiClient::new));
            }
            if (type == PolicyPublishCommand.class) {
              return type.cast(new PolicyPublishCommand(environment, stdout, ApiClient::new));
            }
            if (type == PseudonymiseCommand.class) {
              return type.cast(new PseudonymiseCommand(environment, UUID::randomUUID));
            }
            return defaults.create(type);
          }
        };
    CommandLine commandLine = new CommandLine(new Ova(), factory);
    commandLine.setExecutionStrategy(parseResult -> {
      Integer help = CommandLine.executeHelpRequest(parseResult);
      if (help != null) {
        return help;
      }
      Optional<String> level = LogSettings.level(environment);
      if (level.isEmpty()) {
        CommandLine.ParseResult sub = parseResult.subcommand();
        String name = sub == null ? "ova" : sub.commandSpec().name();
        if (LOGGING_COMMANDS.contains(name)) {
          LOG.atError()
              .setMessage("config.invalid")
              .addKeyValue("command", name)
              .addKeyValue("setting", LogSettings.LEVEL)
              .addKeyValue("problem", LogSettings.LEVEL + " " + LogSettings.PROBLEM)
              .log();
        } else {
          parseResult
              .commandSpec()
              .commandLine()
              .getErr()
              .println("ova " + name + ": " + LogSettings.LEVEL + " " + LogSettings.PROBLEM);
        }
        return INVALID;
      }
      if (environment.containsKey(LogSettings.LEVEL)) {
        LogSettings.apply(level.get());
      }
      return new CommandLine.RunLast().execute(parseResult);
    });
    return commandLine;
  }

  /** The commands that log JSON lines; the others write readable messages (AC-3). */
  static final Set<String> LOGGING_COMMANDS = Set.of("serve", "migrate", "pseudonymise");

  private static final Logger LOG = LoggerFactory.getLogger(Ova.class);

  /** Version from the JAR manifest. */
  static final class Version implements CommandLine.IVersionProvider {
    @Override
    public String[] getVersion() {
      String version = Ova.class.getPackage().getImplementationVersion();
      return new String[] {"ova " + (version == null ? "development" : version)};
    }
  }
}
