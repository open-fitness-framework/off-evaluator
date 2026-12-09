package org.openfitnessframework.off.evaluator.policy;

import java.util.List;
import java.util.Objects;

/**
 * The changes from one policy to another, by meaning. Holds no retired state, no change records and
 * no judgement of a change.
 *
 * @param oldPolicyId {@code id} of the old policy
 * @param newPolicyId {@code id} of the new policy
 * @param oldDigest SHA-256 of the old bytes
 * @param newDigest SHA-256 of the new bytes
 * @param changes every change, one entry each; empty if there is no change in content
 */
public record PolicyDiff(
    String oldPolicyId,
    String newPolicyId,
    String oldDigest,
    String newDigest,
    List<PolicyChange> changes) {

  /** Copies the list. */
  public PolicyDiff {
    Objects.requireNonNull(oldPolicyId, "oldPolicyId");
    Objects.requireNonNull(newPolicyId, "newPolicyId");
    Objects.requireNonNull(oldDigest, "oldDigest");
    Objects.requireNonNull(newDigest, "newDigest");
    changes = List.copyOf(changes);
  }

  /**
   * Tells whether both sides have the same policy {@code id}.
   *
   * @return {@code false} if two different policies were compared
   */
  public boolean samePolicy() {
    return oldPolicyId.equals(newPolicyId);
  }

  /**
   * Tells whether the bytes of both sides are identical.
   *
   * @return {@code true} if the digests are equal
   */
  public boolean digestsEqual() {
    return oldDigest.equals(newDigest);
  }

  /**
   * Tells whether the policies mean the same, e.g. differ only in formatting or order.
   *
   * @return {@code true} if there is no change in content
   */
  public boolean noChangeInContent() {
    return changes.isEmpty();
  }
}
