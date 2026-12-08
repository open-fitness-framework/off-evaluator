package org.openfitnessframework.off.evaluator.server.cli;

import java.util.Map;
import java.util.concurrent.Callable;
import org.flywaydb.core.api.FlywayException;
import org.openfitnessframework.off.evaluator.db.DatabaseMigrator;
import org.openfitnessframework.off.evaluator.db.MigrationOutcome;
import org.openfitnessframework.off.evaluator.server.config.ConfigurationException;
import org.openfitnessframework.off.evaluator.server.config.DatabaseConfiguration;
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
      return 0;
    } catch (ConfigurationException e) {
      commandLine.getErr().println("ova migrate: " + e.getMessage());
      return Ova.INVALID;
    } catch (FlywayException e) {
      commandLine.getErr().println("ova migrate: migration failed: " + e.getMessage());
      return Ova.FAILED;
    }
  }
}
