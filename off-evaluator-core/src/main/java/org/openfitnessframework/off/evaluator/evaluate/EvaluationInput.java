package org.openfitnessframework.off.evaluator.evaluate;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * One evaluation call.
 *
 * @param request the request bytes exactly as received
 * @param files the supplied files exactly as received; their order has no effect
 * @param organisation the caller's organisation
 * @param decidedAt the caller's {@code decidedAt}; {@code null} to take it from the clock
 */
// the bytes are handed on unchanged and never copied, for the byte budget
@SuppressWarnings("ArrayRecordComponent")
public record EvaluationInput(
    byte[] request, List<byte[]> files, String organisation, @Nullable Instant decidedAt) {
  /** Checks that nothing is missing. */
  public EvaluationInput {
    Objects.requireNonNull(request, "request");
    files = List.copyOf(files);
    Objects.requireNonNull(organisation, "organisation");
  }
}
