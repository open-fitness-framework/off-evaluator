package org.openfitnessframework.off.evaluator.db;

import javax.sql.DataSource;
import org.postgresql.ds.PGSimpleDataSource;

/** Unpooled connections from the settings {@code ova migrate} reads, for operator commands. */
public final class DataSources {

  /** Seconds to wait for a connection before the database counts as unreachable. */
  static final int CONNECT_TIMEOUT_SECONDS = 10;

  private DataSources() {}

  /**
   * Creates a data source that opens a new connection per use.
   *
   * @param settings connection settings
   * @return the data source
   */
  public static DataSource unpooled(DatabaseSettings settings) {
    PGSimpleDataSource dataSource = new PGSimpleDataSource();
    dataSource.setURL(settings.url());
    dataSource.setUser(settings.user());
    dataSource.setPassword(settings.password());
    dataSource.setConnectTimeout(CONNECT_TIMEOUT_SECONDS);
    return dataSource;
  }
}
