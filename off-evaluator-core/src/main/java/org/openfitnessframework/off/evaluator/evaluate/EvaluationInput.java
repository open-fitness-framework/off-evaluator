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
 * @param requestId the {@code id} under which the request is pinned in the decision; {@code null}
 *     for the request's own absolute-URI {@code id} (PROJ-7). A conformance case pins the request
 *     by its artifact index entry (PROJ-9)
 */
// the bytes are handed on unchanged and never copied, for the byte budget
@SuppressWarnings("ArrayRecordComponent")
public record EvaluationInput(
    byte[] request,
    List<byte[]> files,
    String organisation,
    @Nullable Instant decidedAt,
    @Nullable String requestId) {
  /** Checks that nothing is missing. */
  public EvaluationInput {
    Objects.requireNonNull(request, "request");
    files = List.copyOf(files);
    Objects.requireNonNull(organisation, "organisation");
  }

  /**
   * One call with the request pinned by its own {@code id}.
   *
   * @param request the request bytes exactly as received
   * @param files the supplied files exactly as received
   * @param organisation the caller's organisation
   * @param decidedAt the caller's {@code decidedAt}; {@code null} to take it from the clock
   */
  public EvaluationInput(
      byte[] request, List<byte[]> files, String organisation, @Nullable Instant decidedAt) {
    this(request, files, organisation, decidedAt, null);
  }
}
