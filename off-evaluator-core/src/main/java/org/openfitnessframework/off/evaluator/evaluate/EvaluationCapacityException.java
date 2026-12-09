package org.openfitnessframework.off.evaluator.evaluate;

import java.io.Serial;

/**
 * The instance's byte budget had no room for an evaluation in time (AC-40): {@code 503
 * EVALUATION_CAPACITY}, no decision.
 */
public final class EvaluationCapacityException extends RuntimeException {

  @Serial private static final long serialVersionUID = 1L;

  /**
   * Creates the exception.
   *
   * @param message why
   */
  public EvaluationCapacityException(String message) {
    super(message, null, false, false);
  }
}
