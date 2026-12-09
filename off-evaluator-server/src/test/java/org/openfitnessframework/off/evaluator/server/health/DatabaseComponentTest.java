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
  void timeoutWhenADatabaseWithPooledConnectionsStopsAnswering()
      throws IOException, SQLException, InterruptedException {
    DatabaseSettings target = database("paused");
    new DatabaseMigrator().migrate(target);
    try (PausableProxy proxy = new PausableProxy(postgres.getPort())) {
      DatabaseSettings settings =
          new DatabaseSettings(
              "jdbc:postgresql://127.0.0.1:" + proxy.port() + "/paused", "postgres", "unused");
      try (DatabaseReadiness pool = new DatabaseReadiness(settings)) {
        DatabaseComponent db = new DatabaseComponent(pool.dataSource());
        assertThat(db.check()).isEqualTo(Outcome.UP);
        // past the pool's window in which a recently used connection is handed out unchecked
        Thread.sleep(1_000);

        // like `docker pause`: open connections stay open, nothing answers any more
        proxy.pause();

        for (int call = 0; call < 2; call++) {
          long start = System.nanoTime();
          Outcome outcome = db.check();
          Duration took = Duration.ofNanos(System.nanoTime() - start);

          assertThat(outcome).isEqualTo(Outcome.down(Outcome.TIMEOUT));
          assertThat(took).isLessThan(Duration.ofSeconds(3));
        }
      }
    }
  }

  @Test
  void connectionFailedWhenADatabaseWithPooledConnectionsStops()
      throws IOException, SQLException, InterruptedException {
    DatabaseSettings target = database("stopped");
    new DatabaseMigrator().migrate(target);
    try (PausableProxy proxy = new PausableProxy(postgres.getPort())) {
      DatabaseSettings settings =
          new DatabaseSettings(
              "jdbc:postgresql://127.0.0.1:" + proxy.port() + "/stopped", "postgres", "unused");
      try (DatabaseReadiness pool = new DatabaseReadiness(settings)) {
        DatabaseComponent db = new DatabaseComponent(pool.dataSource());
        assertThat(db.check()).isEqualTo(Outcome.UP);
        Thread.sleep(1_000);

        // like a stopped PostgreSQL: open connections drop, new ones are refused
        proxy.stop();

        for (int call = 0; call < 2; call++) {
          assertThat(db.check()).isEqualTo(Outcome.down("connection failed"));
        }
      }
    }
  }

  /** A TCP proxy that can stop answering while keeping every connection open, or stop. */
  private static final class PausableProxy implements AutoCloseable {
    private final ServerSocket server;
    private final int targetPort;
    private final List<Socket> sockets = new ArrayList<>();
    private final Thread acceptor;
    private volatile boolean paused;

    PausableProxy(int targetPort) throws IOException {
      this.targetPort = targetPort;
      this.server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
      this.acceptor = Thread.ofVirtual().start(this::accept);
    }

    int port() {
      return server.getLocalPort();
    }

    void pause() {
      paused = true;
    }

    private void accept() {
      try {
        while (true) {
          Socket client = server.accept();
          remember(client);
          if (paused) {
            continue;
          }
          Socket upstream = new Socket(InetAddress.getLoopbackAddress(), targetPort);
          remember(upstream);
          Thread.ofVirtual().start(() -> pump(client, upstream));
          Thread.ofVirtual().start(() -> pump(upstream, client));
        }
      } catch (IOException e) {
        // closed at the end of the test
      }
    }

    private void remember(Socket socket) {
      synchronized (sockets) {
        sockets.add(socket);
      }
    }

    private void pump(Socket from, Socket to) {
      byte[] buffer = new byte[8192];
      try {
        int read;
        while ((read = from.getInputStream().read(buffer)) >= 0) {
          if (paused) {
            // swallow everything, as a stopped process would
            continue;
          }
          to.getOutputStream().write(buffer, 0, read);
          to.getOutputStream().flush();
        }
      } catch (IOException e) {
        // closed at the end of the test
      }
    }

    /** Stops like a database process: closes every connection and refuses new ones. */
    void stop() throws IOException {
      close();
    }

    @Override
    public void close() throws IOException {
      server.close();
      try {
        acceptor.join();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      synchronized (sockets) {
        for (Socket socket : sockets) {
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
                    "timed out", new SQLException("This connection has been closed.", "08003"))))
        .isTrue();
    assertThat(
            DatabaseComponent.notAnswering(
                new SQLException("I/O error", "08006", new SocketTimeoutException("read"))))
        .isTrue();
    assertThat(DatabaseComponent.notAnswering(new SQLException("syntax error", "42601"))).isFalse();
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
