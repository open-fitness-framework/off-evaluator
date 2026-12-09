package org.openfitnessframework.off.evaluator.policy;

import java.util.List;
import java.util.Objects;

/**
 * A policy of an organisation with all its versions.
 *
 * @param policyId the policy {@code id}
 * @param versions the versions in publication order, retired ones included
 */
public record PolicyHistory(String policyId, List<PolicyVersion> versions) {

  /** Copies the list. */
  public PolicyHistory {
    Objects.requireNonNull(policyId, "policyId");
    versions = List.copyOf(versions);
  }
}
