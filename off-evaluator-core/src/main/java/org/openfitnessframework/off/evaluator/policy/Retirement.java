package org.openfitnessframework.off.evaluator.policy;

import java.time.Instant;
import java.util.Objects;

/**
 * When and by whom a version was retired, from its {@code retired} change record.
 *
 * @param at time of the retirement
 * @param sub the {@code sub} that retired it (or its pseudonym)
 */
public record Retirement(Instant at, String sub) {

  /** Checks that nothing is missing. */
  public Retirement {
    Objects.requireNonNull(at, "at");
    Objects.requireNonNull(sub, "sub");
  }
}
