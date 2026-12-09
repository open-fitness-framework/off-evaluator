package org.openfitnessframework.off.evaluator.policy;

import java.util.List;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.TrustPolicy;

/** Reads bytes as a trust policy with off-core, after the size check. */
final class PolicyBytes {

  private PolicyBytes() {}

  /** The outcome of reading bytes. */
  sealed interface Reading {}

  /**
   * Valid policy.
   *
   * @param policy the policy
   * @param digest SHA-256 of the bytes, lower-case hex
   */
  record Valid(TrustPolicy policy, String digest) implements Reading {}

  /**
   * More than the limit; not parsed.
   *
   * @param size the size
   */
  record TooLarge(long size) implements Reading {}

  /**
   * Not a valid policy.
   *
   * @param violations all violations
   */
  record Invalid(List<PolicyViolation> violations) implements Reading {}

  static Reading read(byte[] bytes) {
    if (bytes.length > StoreInput.MAX_POLICY_BYTES) {
      return new TooLarge(bytes.length);
    }
    Validation<TrustPolicy> policy = TrustPolicy.read(bytes);
    if (!policy.isValid()) {
      return new Invalid(PolicyViolation.of(policy.violations()));
    }
    return new Valid(policy.value(), Digests.sha256(bytes).value());
  }
}
