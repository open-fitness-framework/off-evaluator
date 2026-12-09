package org.openfitnessframework.off.evaluator.server.health;

/** One component of {@code /health}. */
public interface HealthComponent {

  /**
   * The name in {@code checks}, as listed in {@code health.components}.
   *
   * @return e.g. {@code db}
   */
  String name();

  /**
   * Whether the component counts for {@code /readyz} and makes {@code /health} {@code down}.
   *
   * @return {@code true} if critical
   */
  boolean critical();

  /**
   * Checks the component once. May block; {@link HealthChecks} cuts it off after its limit.
   *
   * @return the outcome
   */
  Outcome check();
}
