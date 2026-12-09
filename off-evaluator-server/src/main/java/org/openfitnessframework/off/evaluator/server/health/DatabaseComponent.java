package org.openfitnessframework.off.evaluator.server.health;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Statement;
import java.util.Objects;
import javax.sql.DataSource;
import org.openfitnessframework.off.evaluator.db.SchemaVersion;

/**
 * {@code db} (AC-6, EC-4): critical. Up only if {@code SELECT 1} answers within the limit and the
 * newest migration shipped in the image is applied.
 */
public final class DatabaseComponent implements HealthComponent {

  /** The component's name. */
  public static final String NAME = "db";

  /** Most time for each query, in seconds (the pool waits at most 2 seconds for a connection). */
  static final int QUERY_TIMEOUT_SECONDS = 2;

  private final DataSource dataSource;

  /**
   * Creates the component.
   *
   * @param dataSource the pool of the policy store
   */
  public DatabaseComponent(DataSource dataSource) {
    this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
  }

  @Override
  public String name() {
    return NAME;
  }

  @Override
  public boolean critical() {
    return true;
  }

  @Override
  public Outcome check() {
    try (Connection connection = dataSource.getConnection()) {
      try (Statement statement = connection.createStatement()) {
        statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
        statement.execute("SELECT 1");
      }
      return SchemaVersion.newestApplied(connection, QUERY_TIMEOUT_SECONDS)
          ? Outcome.UP
          : Outcome.down("migration pending");
    } catch (SQLTimeoutException e) {
      return Outcome.down(Outcome.TIMEOUT);
    } catch (SQLException e) {
      // never the message: it can name the host, the role or the database
      return Outcome.down("connection failed");
    }
  }
}
