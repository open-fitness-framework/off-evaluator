package org.openfitnessframework.off.evaluator.server;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.openfitnessframework.off.evaluator.db.DatabaseSettings;

/** Embedded PostgreSQL and environments pointing to it, or to a closed port, for tests. */
public final class TestDatabase {

  private TestDatabase() {}

  /**
   * Settings for the {@code postgres} database of an embedded instance.
   *
   * @param postgres the instance
   * @return settings
   */
  public static DatabaseSettings settings(EmbeddedPostgres postgres) {
    return new DatabaseSettings(postgres.getJdbcUrl("postgres", "postgres"), "postgres", "unused");
  }

  /**
   * Settings for a port nothing listens on.
   *
   * @return settings
   */
  public static DatabaseSettings unreachable() {
    try (ServerSocket socket = new ServerSocket(0)) {
      return new DatabaseSettings(
          "jdbc:postgresql://127.0.0.1:" + socket.getLocalPort() + "/ova", "ova", "test-only");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /**
   * The environment of the commands for the given settings; the password goes into a file.
   *
   * @param settings settings
   * @param dir directory for the password file
   * @return environment variables
   */
  public static Map<String, String> environment(DatabaseSettings settings, Path dir) {
    try {
      Path file = Files.writeString(dir.resolve("db-password"), settings.password() + "\n");
      return Map.of(
          "OVA_DATABASE_URL", settings.url(),
          "OVA_DATABASE_USER", settings.user(),
          "OVA_DATABASE_PASSWORD_FILE", file.toString());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
