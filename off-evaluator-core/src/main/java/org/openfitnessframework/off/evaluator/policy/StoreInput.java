package org.openfitnessframework.off.evaluator.policy;

import java.util.Optional;

/** The store's rules for organisations, {@code sub}s and sizes (PROJ-4, AC-6 and AC-7). */
public final class StoreInput {

  /** Most bytes of one version: 16 MiB, off-core's limit for every artifact. */
  public static final int MAX_POLICY_BYTES = 16 * 1024 * 1024;

  /** Most characters of an organisation or a {@code sub}. */
  public static final int MAX_NAME_LENGTH = 255;

  /** Prefix of pseudonyms; no acting {@code sub} may start with it. */
  public static final String ERASED_PREFIX = "erased:";

  private StoreInput() {}

  /**
   * Checks an organisation.
   *
   * @param organisation the organisation
   * @return what is wrong with it, empty if it is fine
   */
  public static Optional<String> organisationProblem(String organisation) {
    return nameProblem("organisation", organisation);
  }

  /**
   * Checks the {@code sub} of someone acting, or one to pseudonymise.
   *
   * @param sub the {@code sub}
   * @return what is wrong with it, empty if it is fine
   */
  public static Optional<String> subProblem(String sub) {
    Optional<String> problem = nameProblem("sub", sub);
    if (problem.isEmpty() && sub.startsWith(ERASED_PREFIX)) {
      return Optional.of("sub must not start with " + ERASED_PREFIX);
    }
    return problem;
  }

  private static Optional<String> nameProblem(String what, String value) {
    int length = value.codePointCount(0, value.length());
    if (length == 0 || length > MAX_NAME_LENGTH) {
      return Optional.of(what + " must have 1 to " + MAX_NAME_LENGTH + " characters");
    }
    if (value.indexOf('\u0000') >= 0) {
      // PostgreSQL text cannot hold U+0000
      return Optional.of(what + " must not contain U+0000");
    }
    return Optional.empty();
  }
}
