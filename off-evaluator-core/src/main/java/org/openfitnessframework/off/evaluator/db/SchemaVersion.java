package org.openfitnessframework.off.evaluator.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * The newest migration shipped with the OVA and whether a database has it applied. Lets {@code ova
 * serve} check the schema without loading Flyway: one query on Flyway's history table.
 */
public final class SchemaVersion {

  /**
   * Version of the newest migration in {@code db/migration}. Raise it with every new migration; a
   * test fails if a migration file has a higher version.
   */
  public static final String NEWEST = "2";

  /** Flyway's history table (its default name, in the connection's default schema). */
  static final String HISTORY_TABLE = "flyway_schema_history";

  private static final String APPLIED =
      "SELECT count(*) FROM " + HISTORY_TABLE + " WHERE version = ? AND success";

  private SchemaVersion() {}

  /**
   * Tells whether the newest shipped migration is applied with success.
   *
   * @param connection an open connection to the OVA's database
   * @param timeoutSeconds most time for the query, in whole seconds greater than zero
   * @return {@code true} if applied; {@code false} if not applied or nothing was migrated yet
   * @throws SQLException if the database cannot answer
   */
  public static boolean newestApplied(Connection connection, int timeoutSeconds)
      throws SQLException {
    if (!historyExists(connection, timeoutSeconds)) {
      return false;
    }
    try (PreparedStatement statement = connection.prepareStatement(APPLIED)) {
      statement.setQueryTimeout(timeoutSeconds);
      statement.setString(1, NEWEST);
      try (ResultSet rs = statement.executeQuery()) {
        return rs.next() && rs.getLong(1) > 0;
      }
    }
  }

  private static boolean historyExists(Connection connection, int timeoutSeconds)
      throws SQLException {
    // to_regclass follows the search path, as Flyway's default schema does
    try (PreparedStatement statement =
        connection.prepareStatement("SELECT to_regclass(?) IS NOT NULL")) {
      statement.setQueryTimeout(timeoutSeconds);
      statement.setString(1, HISTORY_TABLE);
      try (ResultSet rs = statement.executeQuery()) {
        return rs.next() && rs.getBoolean(1);
      }
    }
  }
}
