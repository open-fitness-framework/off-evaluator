package org.openfitnessframework.off.evaluator.resolve;

import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.evaluator.policy.PolicyStore;
import org.openfitnessframework.off.evaluator.policy.StoredPolicy;

/**
 * Trust policies from the policy store: only the organisation's versions that are not retired. A
 * database failure is not hidden as a missing policy: the store's {@code StoreUnavailableException}
 * reaches the caller.
 */
public final class StoreTrustPolicies implements TrustPolicySource {

  private final PolicyStore store;

  /**
   * Creates the source.
   *
   * @param store the policy store
   */
  public StoreTrustPolicies(PolicyStore store) {
    this.store = Objects.requireNonNull(store, "store");
  }

  @Override
  public Optional<byte[]> find(@Nullable String organisation, ArtifactRef ref) {
    if (organisation == null || !ref.digest().algorithm().equals(Digest.SHA_256)) {
      return Optional.empty();
    }
    return store
        .readByDigest(organisation, ref.digest().value())
        .filter(policy -> policy.version().retirement() == null)
        .map(StoredPolicy::bytes);
  }
}
