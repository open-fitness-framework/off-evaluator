package org.openfitnessframework.off.evaluator.resolve;

import java.util.List;
import java.util.Objects;
import org.openfitnessframework.off.core.model.ArtifactRef;

/**
 * The entry of one pinned artifact in the resolution record (AC-18, AC-19).
 *
 * @param role what the artifact is for
 * @param ref its {@code id} and digest
 * @param asked every source that was asked and did not resolve it, in order
 * @param outcome resolved (with the source) or missing
 */
public record RecordEntry(Role role, ArtifactRef ref, List<AskedSource> asked, Outcome outcome) {
  /** Checks that nothing is missing. */
  public RecordEntry {
    Objects.requireNonNull(role, "role");
    Objects.requireNonNull(ref, "ref");
    asked = List.copyOf(asked);
    Objects.requireNonNull(outcome, "outcome");
  }
}
