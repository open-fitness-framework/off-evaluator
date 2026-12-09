package org.openfitnessframework.off.evaluator.policy;

import java.util.Objects;

/** Names one version of a policy of the organisation: by digest or by {@code version}. */
public sealed interface VersionRef {

  /**
   * Returns the policy {@code id}.
   *
   * @return the id
   */
  String policyId();

  /**
   * Names a version by policy {@code id} and digest.
   *
   * @param policyId the policy {@code id}
   * @param digest SHA-256 of the bytes, lower-case hex
   * @return the reference
   */
  static VersionRef byDigest(String policyId, String digest) {
    return new ByDigest(policyId, digest);
  }

  /**
   * Names a version by policy {@code id} and {@code version}.
   *
   * @param policyId the policy {@code id}
   * @param version the {@code version}, compared exactly
   * @return the reference
   */
  static VersionRef byVersion(String policyId, String version) {
    return new ByVersion(policyId, version);
  }

  /**
   * A version named by digest.
   *
   * @param policyId the policy {@code id}
   * @param digest SHA-256 of the bytes, lower-case hex
   */
  record ByDigest(String policyId, String digest) implements VersionRef {
    /** Checks that nothing is missing. */
    public ByDigest {
      Objects.requireNonNull(policyId, "policyId");
      Objects.requireNonNull(digest, "digest");
    }
  }

  /**
   * A version named by {@code version}.
   *
   * @param policyId the policy {@code id}
   * @param version the {@code version}
   */
  record ByVersion(String policyId, String version) implements VersionRef {
    /** Checks that nothing is missing. */
    public ByVersion {
      Objects.requireNonNull(policyId, "policyId");
      Objects.requireNonNull(version, "version");
    }
  }
}
