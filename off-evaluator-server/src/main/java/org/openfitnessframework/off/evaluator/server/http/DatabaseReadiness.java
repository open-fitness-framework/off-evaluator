package org.openfitnessframework.off.evaluator.server.http;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;
import javax.sql.DataSource;
import org.openfitnessframework.off.evaluator.db.DatabaseSettings;
import org.openfitnessframework.off.evaluator.server.metrics.OvaMetrics;

/**
 * Readiness of the policy store: a pooled connection that answers within the time limit. The pool
 * is created without connecting, so {@code ova serve} starts while PostgreSQL is down and {@code
 * /readyz} answers 503 until it is reachable.
 */
public final class DatabaseReadiness implements ReadinessCheck, AutoCloseable {

  /** Upper bound for getting a connection, in milliseconds. */
  static final long CONNECTION_TIMEOUT_MILLIS = 2_000;

  /** Upper bound for the validity check of a connection, in seconds. */
  static final int VALIDATION_TIMEOUT_SECONDS = 1;

  private final HikariDataSource dataSource;

  /**
   * Creates the pool without opening a connection.
   *
   * @param settings connection settings
   */
  public DatabaseReadiness(DatabaseSettings settings) {
    HikariConfig config = new HikariConfig();
    config.setPoolName("ova");
    config.setJdbcUrl(settings.url());
    config.setUsername(settings.user());
    config.setPassword(settings.password());
    config.setMaximumPoolSize(4);
    config.setMinimumIdle(0);
    config.setConnectionTimeout(CONNECTION_TIMEOUT_MILLIS);
    config.setValidationTimeout(VALIDATION_TIMEOUT_SECONDS * 1_000L);
    // Do not fail or block at start when the database is unreachable
    config.setInitializationFailTimeout(-1);
    config.addDataSourceProperty("connectTimeout", "2");
    config.addDataSourceProperty("socketTimeout", "5");
    this.dataSource = new HikariDataSource(config);
  }

  @Override
  public boolean isReady() {
    try (Connection connection = dataSource.getConnection()) {
      return connection.isValid(VALIDATION_TIMEOUT_SECONDS);
    } catch (SQLException | RuntimeException e) {
      return false;
    }
  }

  /**
   * Returns the pool, for the policy store.
   *
   * @return the pooled data source
   */
  public DataSource dataSource() {
    return dataSource;
  }

  /**
   * The pool's connections, for {@code ova_db_pool_connections} (PROJ-13).
   *
   * @return active, idle and pending; empty while the pool is not running
   */
  public Optional<OvaMetrics.PoolState> poolState() {
    HikariPoolMXBean bean = dataSource.isClosed() ? null : dataSource.getHikariPoolMXBean();
    if (bean == null) {
      return Optional.empty();
    }
    return Optional.of(
        new OvaMetrics.PoolState(
            bean.getActiveConnections(),
            bean.getIdleConnections(),
            bean.getThreadsAwaitingConnection()));
  }

  @Override
  public void close() {
    dataSource.close();
  }
}
