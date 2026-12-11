package org.openfitnessframework.off.evaluator.build;

import java.util.List;
import java.util.Objects;
import org.openfitnessframework.off.evaluator.policy.OpenTrust;

/**
 * {@code record.openTrust} of an open-trust build (PROJ-12, AC-16): how the generated policy came
 * to be pinned, every issuer considered with its outcome, and the keys left out.
 *
 * @param policy stored, reused or (on the command line) generated
 * @param issuers every issuer considered, sorted by URI
 * @param notes the keys left out (AC-4, AC-6)
 */
public record OpenTrustRecord(
    OpenTrustPolicies.Use policy,
    List<OpenTrust.IssuerOutcome> issuers,
    List<OpenTrust.Note> notes) {
  /** Copies the lists. */
  public OpenTrustRecord {
    Objects.requireNonNull(policy, "policy");
    issuers = List.copyOf(issuers);
    notes = List.copyOf(notes);
  }
}
