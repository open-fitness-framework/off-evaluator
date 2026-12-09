package org.openfitnessframework.off.evaluator.server.gateway;

import java.security.PublicKey;
import java.util.Objects;

/**
 * A usable public key of the gateway.
 *
 * @param kid the key id
 * @param algorithm the algorithm the key is for
 * @param key the public key
 */
public record GatewayKey(String kid, Algorithm algorithm, PublicKey key) {

  /** Checks that nothing is missing. */
  public GatewayKey {
    Objects.requireNonNull(kid, "kid");
    Objects.requireNonNull(algorithm, "algorithm");
    Objects.requireNonNull(key, "key");
  }
}
