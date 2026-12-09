package org.openfitnessframework.off.evaluator.policy;

import java.util.Objects;

/** The answer to retiring a version. Only {@link Retired} wrote anything. */
public sealed interface RetireResult {

  /**
   * The version is retired now, with its {@code retired} change record.
   *
   * @param version the version, retired
   */
  record Retired(PolicyVersion version) implements RetireResult {
    /** Checks that nothing is missing. */
    public Retired {
      Objects.requireNonNull(version, "version");
    }
  }

  /**
   * The version was retired before; nothing changed.
   *
   * @param version the version
   */
  record AlreadyRetired(PolicyVersion version) implements RetireResult {
    /** Checks that nothing is missing. */
    public AlreadyRetired {
      Objects.requireNonNull(version, "version");
    }
  }

  /** The organisation has no such version. */
  record NotFound() implements RetireResult {}

  /**
   * Refused: the {@code sub} breaks the store's rules.
   *
   * @param problem what is wrong, without the value
   */
  record InvalidInput(String problem) implements RetireResult {
    /** Checks that nothing is missing. */
    public InvalidInput {
      Objects.requireNonNull(problem, "problem");
    }
  }
}
