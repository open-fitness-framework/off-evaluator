package org.openfitnessframework.off.evaluator.server.health;

import java.net.SocketTimeoutException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.SQLTransientConnectionException;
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
    } catch (SQLException e) {
      // never the message: it can name the host, the role or the database
      return Outcome.down(notAnswering(e) ? Outcome.TIMEOUT : "connection failed");
    }
  }

  /**
   * SQLState "connection does not exist": the pool dropped a pooled connection whose validity check
   * got no answer. A stopped database refuses the next connection attempt at once, which replaces
   * this cause; a database that does not answer leaves it in place.
   */
  private static final String CONNECTION_DOES_NOT_EXIST = "08003";

  /**
   * Whether the check failed because the database does not answer (AC-9): a query or read ran into
   * a timeout, the pool's wait ran out before any connection attempt failed, or the last failure
   * was a pooled connection dropped on validation. A refused or rejected connection stays {@code
   * connection failed}.
   */
  static boolean notAnswering(SQLException e) {
    if (e instanceof SQLTransientConnectionException && e.getCause() == null) {
      // the pool gave up waiting without any failed connection attempt
      return true;
    }
    // bounded, in case of a cycle in the chain
    Throwable t = e;
    for (int depth = 0; t != null && depth < 10; depth++, t = t.getCause()) {
      if (t instanceof SocketTimeoutException || t instanceof SQLTimeoutException) {
        return true;
      }
      if (t instanceof SQLException sql && CONNECTION_DOES_NOT_EXIST.equals(sql.getSQLState())) {
        return true;
      }
    }
    return false;
  }
}
