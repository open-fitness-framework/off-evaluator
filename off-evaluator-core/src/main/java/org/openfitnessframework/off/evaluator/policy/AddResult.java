package org.openfitnessframework.off.evaluator.policy;

import java.util.List;
import java.util.Objects;

/** The answer to adding bytes as a new version. Only {@link Added} wrote anything. */
public sealed interface AddResult {

  /**
   * The version was stored with its first change record.
   *
   * @param version the new version
   */
  record Added(PolicyVersion version) implements AddResult {
    /** Checks that nothing is missing. */
    public Added {
      Objects.requireNonNull(version, "version");
    }
  }

  /**
   * The identical bytes are already stored for the organisation and not retired; nothing was
   * written.
   *
   * @param version the stored version
   */
  record AlreadyStored(PolicyVersion version) implements AddResult {
    /** Checks that nothing is missing. */
    public AlreadyStored {
      Objects.requireNonNull(version, "version");
    }
  }

  /**
   * Refused: the organisation already has other bytes under this policy {@code id} and {@code
   * version} (Section 8.2: {@code version} is immutable).
   *
   * @param policyId the policy {@code id}
   * @param version the {@code version}
   * @param storedDigest digest of the stored bytes
   */
  record VersionConflict(String policyId, String version, String storedDigest)
      implements AddResult {
    /** Checks that nothing is missing. */
    public VersionConflict {
      Objects.requireNonNull(policyId, "policyId");
      Objects.requireNonNull(version, "version");
      Objects.requireNonNull(storedDigest, "storedDigest");
    }
  }

  /**
   * Refused: the identical bytes are a retired version; retiring is permanent.
   *
   * @param version the retired version
   */
  record RetiredVersion(PolicyVersion version) implements AddResult {
    /** Checks that nothing is missing. */
    public RetiredVersion {
      Objects.requireNonNull(version, "version");
    }
  }

  /**
   * Refused: off-core does not accept the bytes as a {@code TrustPolicy}.
   *
   * @param violations all violations, in off-core's order
   */
  record InvalidPolicy(List<PolicyViolation> violations) implements AddResult {
    /** Copies the list. */
    public InvalidPolicy {
      violations = List.copyOf(violations);
    }
  }

  /**
   * Refused before parsing: more than {@link StoreInput#MAX_POLICY_BYTES} bytes.
   *
   * @param size the size of the bytes
   * @param limit the limit
   */
  record TooLarge(long size, long limit) implements AddResult {}

  /**
   * Refused: the organisation or the {@code sub} breaks the store's rules.
   *
   * @param problem what is wrong, without the value
   */
  record InvalidInput(String problem) implements AddResult {
    /** Checks that nothing is missing. */
    public InvalidInput {
      Objects.requireNonNull(problem, "problem");
    }
  }
}
