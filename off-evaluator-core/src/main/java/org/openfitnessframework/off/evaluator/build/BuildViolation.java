package org.openfitnessframework.off.evaluator.build;

import java.util.Objects;

/**
 * One issue of a build body or of the request built from it (AC-3, AC-12).
 *
 * @param pointer the JSON pointer of the issue, into the body or the request; prefixed {@code
 *     /profile} for the profile's
 * @param code the code, e.g. {@code UNKNOWN_MEMBER} or off-core's violation code
 */
public record BuildViolation(String pointer, String code) {
  /** Checks that nothing is missing. */
  public BuildViolation {
    Objects.requireNonNull(pointer, "pointer");
    Objects.requireNonNull(code, "code");
  }
}
