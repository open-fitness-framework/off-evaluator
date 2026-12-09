package org.openfitnessframework.off.evaluator.server.health;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * The outcome of one check of a component.
 *
 * @param up whether the component is up
 * @param error why it is down: a short fixed text, never an exception message, URL or credential;
 *     {@code null} when up
 */
public record Outcome(boolean up, @Nullable String error) {

  /** The component is up. */
  public static final Outcome UP = new Outcome(true, null);

  /** Error of a check that did not finish within its limit. */
  public static final String TIMEOUT = "timeout";

  /** Checks that a down outcome has an error and an up one has none. */
  public Outcome {
    if (up != (error == null)) {
      throw new IllegalArgumentException("an outcome is up without error or down with one");
    }
  }

  /**
   * The component is down.
   *
   * @param error a short fixed text
   * @return the outcome
   */
  public static Outcome down(String error) {
    return new Outcome(false, Objects.requireNonNull(error, "error"));
  }
}
