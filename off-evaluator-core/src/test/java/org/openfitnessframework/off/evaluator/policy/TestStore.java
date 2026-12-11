package org.openfitnessframework.off.evaluator.policy;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.openfitnessframework.off.evaluator.db.DatabaseMigrator;
import org.openfitnessframework.off.evaluator.db.DatabaseSettings;

/** Fresh, migrated databases on an embedded PostgreSQL. */
public final class TestStore {

  private static final AtomicInteger COUNTER = new AtomicInteger();

  private TestStore() {}

  /** Creates a new database and applies the shipped migrations, as {@code ova migrate} does. */
  public static DataSource freshDatabase(EmbeddedPostgres postgres) {
    String name = "store_" + COUNTER.incrementAndGet();
    execute(postgres.getPostgresDatabase(), "CREATE DATABASE " + name);
    new DatabaseMigrator()
        .migrate(new DatabaseSettings(postgres.getJdbcUrl("postgres", name), "postgres", "unused"));
    return postgres.getDatabase("postgres", name);
  }

  public static void execute(DataSource dataSource, String sql) {
    try (Connection c = dataSource.getConnection();
        Statement s = c.createStatement()) {
      s.execute(sql);
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  public static long count(DataSource dataSource, String sql) {
    try (Connection c = dataSource.getConnection();
        Statement s = c.createStatement();
        ResultSet rs = s.executeQuery(sql)) {
      rs.next();
      return rs.getLong(1);
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }
}
