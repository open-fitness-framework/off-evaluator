package org.openfitnessframework.off.evaluator.policy;

import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * The result of pseudonymising a {@code sub}.
 *
 * @param pseudonym the new pseudonym {@code erased:<uuid>}, {@code null} if no record carried the
 *     {@code sub}
 * @param recordsChanged number of change records that carry the pseudonym now
 * @param organisations number of organisations these records belong to
 */
public record Pseudonymisation(@Nullable String pseudonym, int recordsChanged, int organisations) {

  /**
   * Returns the pseudonym, if anything changed.
   *
   * @return the pseudonym
   */
  public Optional<String> pseudonymIfChanged() {
    return Optional.ofNullable(pseudonym);
  }
}
