package org.openfitnessframework.off.evaluator.server.http;

/** Decides whether the OVA can serve requests: all critical dependencies answer. */
@FunctionalInterface
public interface ReadinessCheck {

  /**
   * Checks the critical dependencies. Must return within a few seconds and never throw.
   *
   * @return {@code true} if the OVA is ready
   */
  boolean isReady();
}
