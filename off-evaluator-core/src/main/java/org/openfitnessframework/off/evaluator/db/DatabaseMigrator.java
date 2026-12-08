package org.openfitnessframework.off.evaluator.db;

import java.util.List;
import java.util.Optional;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.output.MigrateResult;
import org.jspecify.annotations.Nullable;

/**
 * Applies the SQL migrations shipped in {@code db/migration} with Flyway. Used only by {@code ova
 * migrate}; {@code ova serve} never migrates. Applied migrations are skipped, so a second run
 * changes nothing.
 */
public final class DatabaseMigrator {

  /** Classpath location of the migrations shipped with the OVA. */
  public static final String MIGRATIONS = "classpath:db/migration";

  private final List<String> locations;

  /** Creates a migrator for the migrations shipped with the OVA. */
  public DatabaseMigrator() {
    this(List.of(MIGRATIONS));
  }

  DatabaseMigrator(List<String> locations) {
    this.locations = List.copyOf(locations);
  }

  /**
   * Applies all pending migrations.
   *
   * @param settings connection settings
   * @return how many migrations were applied and the resulting schema version
   * @throws org.flywaydb.core.api.FlywayException if the database is unreachable or a migration
   *     fails
   */
  public MigrationOutcome migrate(DatabaseSettings settings) {
    Flyway flyway =
        Flyway.configure(DatabaseMigrator.class.getClassLoader())
            .dataSource(settings.url(), settings.user(), settings.password())
            .locations(locations.toArray(String[]::new))
            .failOnMissingLocations(false)
            .cleanDisabled(true)
            .load();
    MigrateResult result = flyway.migrate();
    @Nullable String schemaVersion =
        Optional.ofNullable(flyway.info().current())
            .map(MigrationInfo::getVersion)
            .map(MigrationVersion::getVersion)
            .orElse(null);
    return new MigrationOutcome(result.migrationsExecuted, schemaVersion);
  }
}
