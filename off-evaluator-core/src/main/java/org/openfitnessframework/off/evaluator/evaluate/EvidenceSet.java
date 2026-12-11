package org.openfitnessframework.off.evaluator.evaluate;

import java.time.Instant;
import java.util.Objects;

/**
 * How the reports of a built request were gathered (PROJ-11, AC-19, AC-21).
 *
 * @param statement the discovery line, passed to off-core as the caller-stated evidence set; the
 *     first line of {@code limitations}, also in the OVA's own {@code RESOURCE_LIMIT} decision
 * @param deadline the deadline the build's discovery and the resolution share
 */
public record EvidenceSet(String statement, Instant deadline) {
  /** Checks that nothing is missing. */
  public EvidenceSet {
    Objects.requireNonNull(statement, "statement");
    Objects.requireNonNull(deadline, "deadline");
  }
}
