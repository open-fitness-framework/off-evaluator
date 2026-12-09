package org.openfitnessframework.off.evaluator.resolve;

import java.util.Objects;

/** How the resolution of one pinned artifact ended. */
public sealed interface Outcome {

  /**
   * Bytes with the pinned digest were found.
   *
   * @param source the source that held them ({@code supplied}, {@code policy-store}, {@code ofc},
   *     {@code mirror-<n>}, {@code id-location}); for a cache hit the source they were fetched from
   * @param fromCache whether the bytes came from the cache
   */
  record Resolved(String source, boolean fromCache) implements Outcome {
    /** Checks that nothing is missing. */
    public Resolved {
      Objects.requireNonNull(source, "source");
    }
  }

  /** No source held bytes with the pinned digest. */
  record Missing() implements Outcome {}
}
