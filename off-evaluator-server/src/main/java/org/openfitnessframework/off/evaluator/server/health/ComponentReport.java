package org.openfitnessframework.off.evaluator.server.health;

import org.jspecify.annotations.Nullable;

/**
 * The state of one component in {@code /health}.
 *
 * @param name the component's name
 * @param critical whether it is critical
 * @param up whether it is up
 * @param latencyMs how long the check took, when up
 * @param error why it is down, when down
 */
public record ComponentReport(
    String name, boolean critical, boolean up, long latencyMs, @Nullable String error) {}
