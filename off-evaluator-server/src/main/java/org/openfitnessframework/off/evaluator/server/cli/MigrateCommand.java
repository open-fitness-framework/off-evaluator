package org.openfitnessframework.off.evaluator.server.cli;

import java.sql.SQLException;
import java.util.Map;
import java.util.concurrent.Callable;
import org.flywaydb.core.api.FlywayException;
import org.openfitnessframework.off.evaluator.db.DatabaseMigrator;
import org.openfitnessframework.off.evaluator.db.MigrationOutcome;
import org.openfitnessframework.off.evaluator.server.config.ConfigurationException;
import org.openfitnessframework.off.evaluator.server.config.DatabaseConfiguration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import picocli.CommandLine;
import picocli.CommandLine.Command;

/** {@code ova migrate}: apply the database migrations of this version, then exit. */
@Command(
    name = "migrate",
    mixinStandardHelpOptions = true,
    description = {
      "Apply the database migrations of this version and exit.",
      "Reads OVA_DATABASE_URL, OVA_DATABASE_USER and OVA_DATABASE_PASSWORD_FILE.",
      "Example: ova migrate"
    },
    exitCodeListHeading = "%nExit codes:%n",
    exitCodeList = {
      "0:All migrations are applied.",
      "1:A migration failed or the database is unreachable.",
      "2:Invalid configuration."
    })
final class MigrateCommand implements Callable<Integer> {

  private static final Logger LOG = LoggerFactory.getLogger(MigrateCommand.class);

  private final Map<String, String> environment;

  @CommandLine.Spec CommandLine.Model.@org.jspecify.annotations.Nullable CommandSpec spec;

  MigrateCommand(Map<String, String> environment) {
    this.environment = environment;
  }

  @Override
  public Integer call() {
    CommandLine commandLine = java.util.Objects.requireNonNull(spec).commandLine();
    try {
      MigrationOutcome outcome =
          new DatabaseMigrator().migrate(DatabaseConfiguration.fromEnvironment(environment));
      commandLine
          .getOut()
          .printf(
              "Applied %d migration(s); schema version: %s%n",
              outcome.migrationsApplied(),
              outcome.schemaVersion() == null ? "none" : outcome.schemaVersion());
      commandLine.getOut().flush();
      LOG.atInfo()
          .setMessage("migrate.completed")
          .addKeyValue("migrationsApplied", outcome.migrationsApplied())
          .addKeyValue("schemaVersion", outcome.schemaVersion())
          .log();
      return 0;
    } catch (ConfigurationException e) {
      CommandEvents.invalid("migrate", java.util.Objects.requireNonNullElse(e.getMessage(), ""));
      return Ova.INVALID;
    } catch (FlywayException e) {
      // AC-7: the class, frames and SQL state; never the message, which can quote statements
      LOG.atError()
          .setMessage("migrate.failed")
          .addKeyValue("sqlState", sqlState(e))
          .setCause(e)
          .log();
      return Ova.FAILED;
    }
  }

  /** The SQL state of the first {@link SQLException} among the causes, if any. */
  static @org.jspecify.annotations.Nullable String sqlState(Throwable e) {
    Throwable t = e;
    for (int depth = 0; t != null && depth < 32; depth++, t = t.getCause()) {
      if (t instanceof SQLException sql) {
        return sql.getSQLState();
      }
    }
    return null;
  }
}
