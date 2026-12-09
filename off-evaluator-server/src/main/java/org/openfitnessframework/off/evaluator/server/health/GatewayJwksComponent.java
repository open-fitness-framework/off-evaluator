package org.openfitnessframework.off.evaluator.server.health;

import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * {@code gateway-jwks} (AC-7): only with a gateway, never critical. Up while the JWKS cache of
 * PROJ-5 holds a copy younger than {@code OVA_GATEWAY_JWKS_MAX_AGE}.
 */
public final class GatewayJwksComponent implements HealthComponent {

  /** The component's name. */
  public static final String NAME = "gateway-jwks";

  private final BooleanSupplier usableCopy;

  /**
   * Creates the component.
   *
   * @param usableCopy tells whether the cache holds a usable copy, e.g. {@code
   *     GatewayKeys::hasUsableCopy}
   */
  public GatewayJwksComponent(BooleanSupplier usableCopy) {
    this.usableCopy = Objects.requireNonNull(usableCopy, "usableCopy");
  }

  @Override
  public String name() {
    return NAME;
  }

  @Override
  public boolean critical() {
    return false;
  }

  @Override
  public Outcome check() {
    return usableCopy.getAsBoolean() ? Outcome.UP : Outcome.down("no current copy");
  }
}
