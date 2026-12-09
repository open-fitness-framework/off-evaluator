package org.openfitnessframework.off.evaluator.policy;

import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * One policy of an organisation in the list of policies.
 *
 * @param policyId the policy {@code id}
 * @param newest {@code version} and digest of the newest version that is not retired; {@code null}
 *     when all versions are retired
 * @param versionCount number of versions, retired ones included
 */
public record PolicySummary(String policyId, @Nullable Newest newest, long versionCount) {

  /** Checks that nothing is missing. */
  public PolicySummary {
    Objects.requireNonNull(policyId, "policyId");
  }

  /**
   * Returns the newest version that is not retired.
   *
   * @return the version, empty when all versions are retired
   */
  public Optional<Newest> newestIfAny() {
    return Optional.ofNullable(newest);
  }

  /**
   * The newest version of a policy that is not retired.
   *
   * @param version the {@code version}
   * @param digest SHA-256 of its bytes, lower-case hex
   */
  public record Newest(String version, String digest) {
    /** Checks that nothing is missing. */
    public Newest {
      Objects.requireNonNull(version, "version");
      Objects.requireNonNull(digest, "digest");
    }
  }
}
