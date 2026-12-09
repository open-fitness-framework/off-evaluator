package org.openfitnessframework.off.evaluator.policy;

import java.util.List;
import java.util.Objects;
import org.openfitnessframework.off.core.Violation;

/**
 * A reason off-core does not accept bytes as a {@code TrustPolicy}: where and which rule.
 * off-core's message is left out, because it can quote policy content.
 *
 * @param pointer JSON Pointer of the place, empty for the whole document
 * @param code off-core's violation code, e.g. {@code MISSING_MEMBER}
 */
public record PolicyViolation(String pointer, String code) {

  /** Checks that nothing is missing. */
  public PolicyViolation {
    Objects.requireNonNull(pointer, "pointer");
    Objects.requireNonNull(code, "code");
  }

  static List<PolicyViolation> of(List<Violation> violations) {
    return violations.stream().map(v -> new PolicyViolation(v.pointer(), v.code().name())).toList();
  }
}
