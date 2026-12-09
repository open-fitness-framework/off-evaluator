package org.openfitnessframework.off.evaluator.policy;

import java.util.Objects;

/**
 * A rule a draft request breaks (PROJ-8, AC-6).
 *
 * @param pointer JSON pointer into the request body
 * @param code the rule, e.g. {@code UNKNOWN_MEMBER}, or off-core's violation code
 */
public record DraftViolation(String pointer, String code) {

  /** Checks that nothing is missing. */
  public DraftViolation {
    Objects.requireNonNull(pointer, "pointer");
    Objects.requireNonNull(code, "code");
  }
}
