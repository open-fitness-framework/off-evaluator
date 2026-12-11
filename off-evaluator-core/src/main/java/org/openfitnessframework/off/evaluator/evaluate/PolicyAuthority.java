package org.openfitnessframework.off.evaluator.evaluate;

import java.util.Set;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationRecord.PolicyState;

/**
 * Which trust policies an organisation authorizes (AC-18, AC-33). The server uses the policy store
 * ({@link StorePolicyAuthority}); a failure of the store is passed on, never hidden as "none".
 */
public interface PolicyAuthority {

  /**
   * The organisation's versions that are not retired.
   *
   * @param organisation the organisation
   * @return policy {@code id} and digest of each; empty without versions
   */
  Set<ArtifactRef> authorized(String organisation);

  /**
   * The state of a pinned policy in the organisation.
   *
   * @param organisation the organisation
   * @param ref the pinned policy
   * @return authorized, retired or not in the store
   */
  PolicyState state(String organisation, ArtifactRef ref);

  /**
   * The pinned policy with its state and, for a version of the organisation, its kind (PROJ-12,
   * AC-15).
   *
   * @param organisation the organisation
   * @param ref the pinned policy
   * @return the record's entry
   */
  default EvaluationRecord.PolicyEntry entry(String organisation, ArtifactRef ref) {
    return new EvaluationRecord.PolicyEntry(ref, state(organisation, ref));
  }
}
