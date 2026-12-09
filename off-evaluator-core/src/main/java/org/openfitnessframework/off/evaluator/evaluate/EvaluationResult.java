package org.openfitnessframework.off.evaluator.evaluate;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.FitnessDecision;

/** The end of one evaluation call. */
public sealed interface EvaluationResult {

  /**
   * A decision was made (also an evaluation error).
   *
   * @param decision the decision
   * @param requestJson the request bytes when they are strict JSON, else {@code null}
   * @param record the evaluation record
   * @param resolvedBytes bytes of all resolved artifacts
   */
  // the request bytes are written into the answer unchanged
  @SuppressWarnings("ArrayRecordComponent")
  record Decided(
      FitnessDecision decision,
      byte @Nullable [] requestJson,
      EvaluationRecord record,
      long resolvedBytes)
      implements EvaluationResult {
    /** Checks that nothing is missing. */
    public Decided {
      Objects.requireNonNull(decision, "decision");
      Objects.requireNonNull(record, "record");
    }
  }

  /** The request's {@code evaluatedAt} is more than 60 s after the clock (AC-24). */
  record EvaluatedAtInFuture() implements EvaluationResult {}

  /** The caller's {@code decidedAt} is earlier than the request's {@code evaluatedAt} (AC-25). */
  record DecidedAtBeforeEvaluatedAt() implements EvaluationResult {}
}
