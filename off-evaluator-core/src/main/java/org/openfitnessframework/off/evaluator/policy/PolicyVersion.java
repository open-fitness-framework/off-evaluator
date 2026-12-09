package org.openfitnessframework.off.evaluator.policy;

import java.time.Instant;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * A stored version of a trust policy, without its bytes.
 *
 * @param organisation the organisation it belongs to
 * @param policyId the policy {@code id}
 * @param version the policy {@code version}, compared exactly
 * @param digest SHA-256 of the exact bytes, lower-case hex
 * @param size size of the bytes
 * @param kind {@code published} or {@code generated}
 * @param addedAt time it was added
 * @param addedBy the {@code sub} that added it (or its pseudonym)
 * @param retirement the retirement, {@code null} while the version is not retired
 */
public record PolicyVersion(
    String organisation,
    String policyId,
    String version,
    String digest,
    long size,
    PolicyKind kind,
    Instant addedAt,
    String addedBy,
    @Nullable Retirement retirement) {

  /** Checks that nothing is missing. */
  public PolicyVersion {
    Objects.requireNonNull(organisation, "organisation");
    Objects.requireNonNull(policyId, "policyId");
    Objects.requireNonNull(version, "version");
    Objects.requireNonNull(digest, "digest");
    Objects.requireNonNull(kind, "kind");
    Objects.requireNonNull(addedAt, "addedAt");
    Objects.requireNonNull(addedBy, "addedBy");
  }

  /**
   * Tells whether the version is retired.
   *
   * @return {@code true} if retired
   */
  public boolean retired() {
    return retirement != null;
  }
}
