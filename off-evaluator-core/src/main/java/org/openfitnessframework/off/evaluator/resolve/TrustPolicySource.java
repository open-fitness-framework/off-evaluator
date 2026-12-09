package org.openfitnessframework.off.evaluator.resolve;

import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.ArtifactRef;

/**
 * The only source of a pinned trust policy (AC-7): the caller organisation's versions that are not
 * retired. The server uses the policy store ({@link StoreTrustPolicies}); a command without a
 * database can supply its own.
 */
@FunctionalInterface
public interface TrustPolicySource {

  /**
   * Finds the bytes of a trust policy version by digest.
   *
   * @param organisation the caller's organisation; {@code null} if there is none
   * @param ref the pinned trust policy
   * @return the bytes of a version that is not retired; empty if there is none
   */
  Optional<byte[]> find(@Nullable String organisation, ArtifactRef ref);
}
