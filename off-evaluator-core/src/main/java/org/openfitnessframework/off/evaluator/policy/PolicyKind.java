package org.openfitnessframework.off.evaluator.policy;

/** How a version entered the store. */
public enum PolicyKind {
  /** Published by a policy administrator. */
  PUBLISHED("published"),
  /** Generated for open trust (PROJ-12). */
  GENERATED("generated");

  private final String code;

  PolicyKind(String code) {
    this.code = code;
  }

  /**
   * Returns the stored and displayed name, also the action of the version's first change record.
   *
   * @return {@code published} or {@code generated}
   */
  public String code() {
    return code;
  }

  /**
   * Returns the kind with the given name.
   *
   * @param code {@code published} or {@code generated}
   * @return the kind
   * @throws IllegalArgumentException for any other name
   */
  public static PolicyKind fromCode(String code) {
    for (PolicyKind kind : values()) {
      if (kind.code.equals(code)) {
        return kind;
      }
    }
    throw new IllegalArgumentException("unknown policy kind");
  }
}
