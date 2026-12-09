package org.openfitnessframework.off.evaluator.server.gateway;

import java.util.Objects;

/**
 * Who calls, from a valid gateway token.
 *
 * @param sub the {@code sub}
 * @param organisation the organisation from the organisation claim
 * @param evaluator holds the role {@code ova:evaluate}
 * @param policyAdmin holds the role {@code ova:policy-admin}
 */
public record Caller(String sub, String organisation, boolean evaluator, boolean policyAdmin) {

  /** Checks that nothing is missing. */
  public Caller {
    Objects.requireNonNull(sub, "sub");
    Objects.requireNonNull(organisation, "organisation");
  }

  /**
   * Tells whether the caller may list, read and diff policies.
   *
   * @return {@code true} with either role
   */
  public boolean mayRead() {
    return evaluator || policyAdmin;
  }

  @Override
  public String toString() {
    // the organisation is a claim value and is not logged
    return "Caller[sub=" + sub + "]";
  }
}
