package org.openfitnessframework.off.evaluator.server.health;

import java.util.List;
import java.util.Locale;

/**
 * The state of all configured components.
 *
 * @param components one entry per configured component, in a fixed order
 */
public record HealthReport(List<ComponentReport> components) {

  /** The overall state. */
  public enum Status {
    /** Every component is up. */
    UP,
    /** Only components that are not critical are down; HTTP 200. */
    DEGRADED,
    /** A critical component is down; HTTP 503. */
    DOWN;

    /**
     * The value in {@code status}.
     *
     * @return {@code up}, {@code degraded} or {@code down}
     */
    public String value() {
      return name().toLowerCase(Locale.ROOT);
    }
  }

  /** Copies the list. */
  public HealthReport {
    components = List.copyOf(components);
  }

  /**
   * The overall state: {@code down} if a critical component is down, {@code degraded} if only
   * others are, otherwise {@code up}.
   *
   * @return the state
   */
  public Status status() {
    Status status = Status.UP;
    for (ComponentReport component : components) {
      if (!component.up()) {
        if (component.critical()) {
          return Status.DOWN;
        }
        status = Status.DEGRADED;
      }
    }
    return status;
  }
}
