/**
 * Health of the OVA (PROJ-3): the components behind {@code /readyz} and {@code /health} ({@code
 * db}, {@code gateway-jwks}, {@code ofc}) and how they are run: one check at a time per component,
 * results shared for a short time, every check cut off after a fixed limit.
 */
@NullMarked
package org.openfitnessframework.off.evaluator.server.health;

import org.jspecify.annotations.NullMarked;
