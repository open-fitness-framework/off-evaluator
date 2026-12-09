package org.openfitnessframework.off.evaluator.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.net.ServerSocket;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Runs the migration setup of {@code ova migrate} against embedded PostgreSQL. */
class DatabaseMigratorIntegrationTest {

  private static EmbeddedPostgres postgres;

  @BeforeAll
  static void startPostgres() throws IOException {
    postgres = EmbeddedPostgres.start();
  }

  @AfterAll
  static void stopPostgres() throws IOException {
    postgres.close();
  }

  private static DatabaseSettings database(String name) throws SQLException {
    try (Connection c = postgres.getPostgresDatabase().getConnection();
        Statement s = c.createStatement()) {
      s.execute("CREATE DATABASE " + name);
    }
    return new DatabaseSettings(postgres.getJdbcUrl("postgres", name), "postgres", "unused");
  }

  @Test
  void shippedMigrationsApplyAndAreIdempotent() throws SQLException {
    DatabaseSettings settings = database("shipped");
    DatabaseMigrator migrator = new DatabaseMigrator();

    MigrationOutcome first = migrator.migrate(settings);
    MigrationOutcome second = migrator.migrate(settings);

    assertThat(first).isEqualTo(new MigrationOutcome(2, "2"));
    assertThat(second).isEqualTo(new MigrationOutcome(0, "2"));
  }

  @Test
  void createsThePolicyStoreOnAnEmptyDatabase() throws SQLException {
    DatabaseSettings settings = database("store");

    new DatabaseMigrator().migrate(settings);

    try (Connection c = postgres.getDatabase("postgres", "store").getConnection();
        Statement s = c.createStatement();
        ResultSet rs =
            s.executeQuery(
                "SELECT count(*) FROM information_schema.tables WHERE table_schema = 'public'"
                    + " AND table_name IN ('policy_version', 'policy_change')")) {
      assertThat(rs.next()).isTrue();
      assertThat(rs.getInt(1)).isEqualTo(2);
    }
  }

  @Test
  void appliesPendingMigrationsOnceInOrder() throws SQLException {
    DatabaseSettings settings = database("probe");
    DatabaseMigrator migrator = new DatabaseMigrator(List.of("classpath:db/test-migration"));

    MigrationOutcome first = migrator.migrate(settings);
    MigrationOutcome second = migrator.migrate(settings);

    assertThat(first).isEqualTo(new MigrationOutcome(1, "1"));
    assertThat(second).isEqualTo(new MigrationOutcome(0, "1"));
    try (Connection c = postgres.getDatabase("postgres", "probe").getConnection();
        Statement s = c.createStatement();
        ResultSet rs = s.executeQuery("SELECT count(*) FROM migration_probe")) {
      assertThat(rs.next()).isTrue();
      assertThat(rs.getInt(1)).isZero();
    }
  }

  @Test
  void newestMigrationCountsAsAppliedOnlyAfterMigrate() throws SQLException {
    // PROJ-3 AC-6, EC-4
    DatabaseSettings settings = database("health");
    try (Connection c = postgres.getDatabase("postgres", "health").getConnection()) {
      assertThat(SchemaVersion.newestApplied(c, 2)).as("nothing migrated").isFalse();
    }
    new DatabaseMigrator().migrate(settings);
    try (Connection c = postgres.getDatabase("postgres", "health").getConnection()) {
      assertThat(SchemaVersion.newestApplied(c, 2)).as("newest applied").isTrue();
    }
  }

  @Test
  void anOlderSchemaDoesNotCountAsTheNewest() throws SQLException {
    // PROJ-3 EC-4: only version 1 applied
    DatabaseSettings settings = database("older");
    new DatabaseMigrator(List.of("classpath:db/test-migration")).migrate(settings);
    try (Connection c = postgres.getDatabase("postgres", "older").getConnection()) {
      assertThat(SchemaVersion.newestApplied(c, 2)).isFalse();
    }
  }

  @Test
  void failsWhenTheDatabaseIsUnreachable() throws IOException {
    int closedPort;
    try (ServerSocket socket = new ServerSocket(0)) {
      closedPort = socket.getLocalPort();
    }
    DatabaseSettings settings =
        new DatabaseSettings(
            "jdbc:postgresql://127.0.0.1:" + closedPort + "/ova?connectTimeout=2",
            "ova",
            "test-only");

    assertThatThrownBy(() -> new DatabaseMigrator().migrate(settings))
        .isInstanceOf(FlywayException.class);
  }

  @Test
  void neverShowsThePassword() {
    DatabaseSettings settings =
        new DatabaseSettings("jdbc:postgresql://db:5432/ova", "ova", "test-only-secret");

    assertThat(settings.toString())
        .contains("jdbc:postgresql://db:5432/ova", "ova")
        .doesNotContain("test-only-secret");
  }
}
