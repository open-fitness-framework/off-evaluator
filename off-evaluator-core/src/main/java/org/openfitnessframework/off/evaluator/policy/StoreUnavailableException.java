package org.openfitnessframework.off.evaluator.policy;

/**
 * The database cannot be reached or a statement failed. Nothing was half-written: every change is
 * one transaction. The message names no content.
 */
public final class StoreUnavailableException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /**
   * Creates the exception.
   *
   * @param cause the database error
   */
  public StoreUnavailableException(Throwable cause) {
    super("the policy store is unavailable", cause);
  }
}
