package org.openfitnessframework.off.evaluator.policy;

import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.SourcePosition;
import org.openfitnessframework.off.core.Violation;

/**
 * A reason off-core does not accept bytes as a {@code TrustPolicy}: where and which rule.
 * off-core's message is left out, because it can quote policy content.
 *
 * @param pointer JSON Pointer of the place, empty for the whole document
 * @param code off-core's violation code, e.g. {@code MISSING_MEMBER}
 * @param position where in the bytes, for JSON syntax errors; {@code null} otherwise
 */
public record PolicyViolation(String pointer, String code, @Nullable Position position) {

  /** Checks that nothing is missing. */
  public PolicyViolation {
    Objects.requireNonNull(pointer, "pointer");
    Objects.requireNonNull(code, "code");
  }

  /**
   * Creates a violation without a position.
   *
   * @param pointer JSON Pointer of the place
   * @param code off-core's violation code
   */
  public PolicyViolation(String pointer, String code) {
    this(pointer, code, null);
  }

  /**
   * A place in the bytes.
   *
   * @param byteOffset offset from the start, counted in bytes from 0
   * @param line line, counted from 1
   * @param column column, counted from 1
   */
  public record Position(long byteOffset, int line, int column) {}

  static List<PolicyViolation> of(List<Violation> violations) {
    return violations.stream()
        .map(v ->
            new PolicyViolation(
                v.pointer(),
                v.code().name(),
                v.sourcePosition().map(PolicyViolation::position).orElse(null)))
        .toList();
  }

  private static Position position(SourcePosition p) {
    return new Position(p.byteOffset(), p.line(), p.column());
  }
}
