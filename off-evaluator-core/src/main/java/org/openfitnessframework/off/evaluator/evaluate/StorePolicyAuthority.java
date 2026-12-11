package org.openfitnessframework.off.evaluator.evaluate;

import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationRecord.PolicyState;
import org.openfitnessframework.off.evaluator.policy.PolicyStore;
import org.openfitnessframework.off.evaluator.policy.PolicyVersion;

/**
 * Authorized policies and policy states from the policy store (PROJ-4). A pinned policy is found by
 * its digest among the organisation's versions, whatever its pinned {@code id} (PROJ-14, AC-1).
 */
public final class StorePolicyAuthority implements PolicyAuthority {

  private final PolicyStore store;

  /**
   * Creates the authority.
   *
   * @param store the policy store
   */
  public StorePolicyAuthority(PolicyStore store) {
    this.store = Objects.requireNonNull(store, "store");
  }

  @Override
  public Set<ArtifactRef> authorized(String organisation) {
    return store.authorizedSet(organisation);
  }

  @Override
  public PolicyState state(String organisation, ArtifactRef ref) {
    return entry(organisation, ref).state();
  }

  @Override
  public EvaluationRecord.PolicyEntry entry(String organisation, ArtifactRef ref) {
    if (!ref.digest().algorithm().equals(Digest.SHA_256)) {
      return new EvaluationRecord.PolicyEntry(ref, PolicyState.NOT_IN_STORE);
    }
    Optional<PolicyVersion> version = store.versionByDigest(organisation, ref.digest().value());
    // PROJ-14 AC-1, AC-2: within the organisation the digest alone identifies a version; the pinned
    // id is a retrieval name (e.g. a location) and need not be the policy's document id
    if (version.isEmpty()) {
      return new EvaluationRecord.PolicyEntry(ref, PolicyState.NOT_IN_STORE);
    }
    PolicyState state =
        version.get().retirement() == null ? PolicyState.AUTHORIZED : PolicyState.RETIRED;
    return new EvaluationRecord.PolicyEntry(ref, state, version.get().kind());
  }
}
