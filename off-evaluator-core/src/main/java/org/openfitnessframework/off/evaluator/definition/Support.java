package org.openfitnessframework.off.evaluator.definition;

/** How this OVA supports an assertion definition (AC-8, AC-34). */
public enum Support {
  /** Supported with the generic checks and the built-in plug-in. */
  PLUGIN("plugin"),
  /** Supported with the generic checks only. */
  GENERIC_ONLY("generic-only"),
  /** Not supported: requirements that use it are {@code UNKNOWN}. */
  UNSUPPORTED("unsupported");

  private final String apiName;

  Support(String apiName) {
    this.apiName = apiName;
  }

  /**
   * The name in the API.
   *
   * @return {@code plugin}, {@code generic-only} or {@code unsupported}
   */
  public String apiName() {
    return apiName;
  }
}
