package org.openfitnessframework.off.evaluator.policy;

import java.sql.SQLException;
import org.jspecify.annotations.Nullable;

/**
 * The database cannot be reached or a statement failed. Nothing was half-written: every change is
 * one transaction.
 *
 * <p>The database error is not kept as the cause: its message can quote bound values, such as
 * policy bytes or a {@code sub}. Only its SQL state is kept, so the message names no content.
 */
public final class StoreUnavailableException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final @Nullable String sqlState;

  /**
   * Creates the exception from a database error.
   *
   * @param error the database error; only its SQL state is kept
   */
  public StoreUnavailableException(Throwable error) {
    this(sqlState(error));
  }

  private StoreUnavailableException(@Nullable String sqlState) {
    super(
        sqlState == null
            ? "the policy store is unavailable"
            : "the policy store is unavailable (SQL state " + sqlState + ")",
        null,
        false,
        false);
    this.sqlState = sqlState;
  }

  /**
   * Returns the SQL state of the database error, if there was one.
   *
   * @return the SQL state, e.g. {@code 08001}, or {@code null}
   */
  public @Nullable String sqlState() {
    return sqlState;
  }

  private static @Nullable String sqlState(Throwable error) {
    for (Throwable t = error; t != null; t = t.getCause()) {
      if (t instanceof SQLException e && e.getSQLState() != null) {
        return e.getSQLState();
      }
    }
    return null;
  }
}
