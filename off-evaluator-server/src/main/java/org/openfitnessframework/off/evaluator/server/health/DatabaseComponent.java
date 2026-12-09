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
    } catch (SQLTimeoutException e) {
      return Outcome.down(Outcome.TIMEOUT);
    } catch (SQLTransientConnectionException e) {
      // the pool gave up waiting for a connection: a timeout unless a connection attempt failed
      return Outcome.down(notAnswering(e) ? Outcome.TIMEOUT : "connection failed");
    } catch (SQLException e) {
      // never the message: it can name the host, the role or the database
      return Outcome.down("connection failed");
    }
  }

  /**
   * Whether the pool's wait ran out because the database does not answer (AC-9): no connection
   * attempt has failed yet, or the last one ran into a timeout. A refused or rejected connection
   * stays {@code connection failed}.
   */
  static boolean notAnswering(SQLTransientConnectionException e) {
    Throwable cause = e.getCause();
    if (cause == null) {
      return true;
    }
    // bounded, in case of a cycle in the chain
    Throwable t = cause;
    for (int depth = 0; t != null && depth < 10; depth++, t = t.getCause()) {
      if (t instanceof SocketTimeoutException || t instanceof SQLTimeoutException) {
        return true;
      }
    }
    return false;
  }
}
