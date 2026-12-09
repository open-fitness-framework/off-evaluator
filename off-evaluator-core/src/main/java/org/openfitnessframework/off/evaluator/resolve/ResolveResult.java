package org.openfitnessframework.off.evaluator.resolve;

import java.util.Objects;

/** The result of resolving the artifacts of one evaluation. */
public sealed interface ResolveResult {

  /**
   * Every source was asked as far as needed.
   *
   * @param record where each artifact came from or why it is missing
   * @param artifacts the verified bytes of the resolved artifacts
   */
  record Completed(ResolutionRecord record, ResolvedArtifacts artifacts) implements ResolveResult {
    /** Checks that nothing is missing. */
    public Completed {
      Objects.requireNonNull(record, "record");
      Objects.requireNonNull(artifacts, "artifacts");
    }
  }

  /**
   * The resolution hit a limit; no artifact is handed on (Section 10.1: {@code RESOURCE_LIMIT}).
   *
   * @param limit which limit
   */
  record ResourceLimit(Limit limit) implements ResolveResult {
    /** Checks that nothing is missing. */
    public ResourceLimit {
      Objects.requireNonNull(limit, "limit");
    }
  }

  /** The limits that end a resolution. */
  enum Limit {
    /** The resolved artifacts exceed the total of the evaluation (PROJ-6 AC-23, PROJ-7 AC-47). */
    TOTAL_BYTES,
    /** The resolution took longer than {@code OVA_RESOLVE_DEADLINE} (AC-24). */
    DEADLINE
  }
}
