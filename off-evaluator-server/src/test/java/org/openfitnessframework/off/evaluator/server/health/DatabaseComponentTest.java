package org.openfitnessframework.off.evaluator.server.health;

import static org.assertj.core.api.Assertions.assertThat;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.evaluator.db.DatabaseMigrator;
import org.openfitnessframework.off.evaluator.db.DatabaseSettings;
import org.openfitnessframework.off.evaluator.server.TestDatabase;
import org.openfitnessframework.off.evaluator.server.http.DatabaseReadiness;

/** PROJ-3 AC-6, EC-4: the component {@code db}. */
class DatabaseComponentTest {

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
  void isCriticalAndNamedDb() {
    DatabaseComponent db = new DatabaseComponent(postgres.getPostgresDatabase());
    assertThat(db.name()).isEqualTo("db");
    assertThat(db.critical()).isTrue();
  }

  @Test
  void downWhileTheNewestMigrationIsPendingAndUpOnceApplied() throws SQLException {
    DatabaseSettings settings = database("pending");
    try (DatabaseReadiness pool = new DatabaseReadiness(settings)) {
      DatabaseComponent db = new DatabaseComponent(pool.dataSource());
      assertThat(db.check()).isEqualTo(Outcome.down("migration pending"));

      new DatabaseMigrator().migrate(settings);

      assertThat(db.check()).isEqualTo(Outcome.UP);
    }
  }

  @Test
  void downWithoutDetailsWhenTheDatabaseIsUnreachable() {
    DatabaseSettings settings = TestDatabase.unreachable();
    try (DatabaseReadiness pool = new DatabaseReadiness(settings)) {
      long start = System.nanoTime();
      Outcome outcome = new DatabaseComponent(pool.dataSource()).check();
      Duration took = Duration.ofNanos(System.nanoTime() - start);

      assertThat(outcome).isEqualTo(Outcome.down("connection failed"));
      assertThat(took).isLessThan(Duration.ofSeconds(3));
    }
  }
}
