package org.openfitnessframework.off.evaluator.resolve;

import java.util.Objects;

/**
 * A source that was asked for an artifact and did not resolve it.
 *
 * @param source {@code supplied}, {@code policy-store}, {@code ofc}, {@code mirror-<n>} or {@code
 *     id-location}
 * @param answer its answer
 */
public record AskedSource(String source, Answer answer) {
  /** Checks that nothing is missing. */
  public AskedSource {
    Objects.requireNonNull(source, "source");
    Objects.requireNonNull(answer, "answer");
  }
}
