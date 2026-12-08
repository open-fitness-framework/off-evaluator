package org.openfitnessframework.off.evaluator;

/** The version of the OFF specification this evaluator implements. */
public final class Specification {

  private static final String VERSION = "0.3-draft";

  private Specification() {}

  /**
   * Returns the specification version, as tracked in docs/PRD.md.
   *
   * @return the version, e.g. {@code 0.3-draft}
   */
  public static String version() {
    return VERSION;
  }
}
