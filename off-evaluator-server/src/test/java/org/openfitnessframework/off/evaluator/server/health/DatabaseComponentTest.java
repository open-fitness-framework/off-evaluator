package org.openfitnessframework.off.evaluator.server.health;

import static org.assertj.core.api.Assertions.assertThat;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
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

  @Test
  void timeoutWhenTheDatabaseAcceptsButNeverAnswers() throws IOException, InterruptedException {
    List<Socket> accepted = new ArrayList<>();
    ServerSocket silent = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
    Thread acceptor =
        Thread.ofVirtual()
            .start(() -> {
              try {
                while (true) {
                  Socket socket = silent.accept();
                  synchronized (accepted) {
                    accepted.add(socket);
                  }
                }
              } catch (IOException e) {
                // closed at the end of the test
              }
            });
    DatabaseSettings settings =
        new DatabaseSettings(
            "jdbc:postgresql://127.0.0.1:" + silent.getLocalPort() + "/ova", "ova", "test-only");
    try (DatabaseReadiness pool = new DatabaseReadiness(settings)) {
      long start = System.nanoTime();
      Outcome outcome = new DatabaseComponent(pool.dataSource()).check();
      Duration took = Duration.ofNanos(System.nanoTime() - start);

      assertThat(outcome).isEqualTo(Outcome.down(Outcome.TIMEOUT));
      assertThat(took).isLessThan(Duration.ofSeconds(3));
    } finally {
      silent.close();
      acceptor.join();
      synchronized (accepted) {
        for (Socket socket : accepted) {
          socket.close();
        }
      }
    }
  }

  @Test
  void tellsATimeoutFromAFailedConnectionAttempt() {
    assertThat(DatabaseComponent.notAnswering(new SQLTransientConnectionException("timed out")))
        .isTrue();
    assertThat(
            DatabaseComponent.notAnswering(
                new SQLTransientConnectionException(
                    "timed out",
                    new SQLException("attempt failed", new SocketTimeoutException("read")))))
        .isTrue();
    assertThat(
            DatabaseComponent.notAnswering(
                new SQLTransientConnectionException(
                    "timed out",
                    new SQLException("attempt failed", new ConnectException("refused")))))
        .isFalse();
    assertThat(
            DatabaseComponent.notAnswering(
                new SQLTransientConnectionException(
                    "timed out", new SQLException("password authentication failed"))))
        .isFalse();
  }
}
