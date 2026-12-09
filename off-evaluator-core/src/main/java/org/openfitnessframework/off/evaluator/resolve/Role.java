package org.openfitnessframework.off.evaluator.resolve;

/** What a pinned artifact is for. */
public enum Role {
  /** The fitness profile. */
  PROFILE("profile"),
  /** The trust policy; resolved from the policy store only. */
  TRUST_POLICY("trustPolicy"),
  /** A report of {@code reportResources}. */
  REPORT("report");

  private final String specName;

  Role(String specName) {
    this.specName = specName;
  }

  /**
   * The name in the resolution record.
   *
   * @return {@code profile}, {@code trustPolicy} or {@code report}
   */
  public String specName() {
    return specName;
  }
}
