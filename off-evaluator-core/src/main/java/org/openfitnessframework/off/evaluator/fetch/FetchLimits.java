package org.openfitnessframework.off.evaluator.fetch;

import java.time.Duration;
import java.util.Objects;

/**
 * The limits of one fetch.
 *
 * @param maxBytes most bytes of a {@code 2xx} body; reading stops beyond it
 * @param connectTimeout most time to connect to the checked address
 * @param timeout most time for the whole fetch, from resolving the host to the last byte
 * @param errorBodyBytes most bytes read from the body of an answer with a status of {@code 4xx} or
 *     {@code 5xx}; {@code 0} reads none
 */
public record FetchLimits(
    int maxBytes, Duration connectTimeout, Duration timeout, int errorBodyBytes) {

  /** Checks the values. */
  public FetchLimits {
    Objects.requireNonNull(connectTimeout, "connectTimeout");
    Objects.requireNonNull(timeout, "timeout");
    if (maxBytes < 0 || errorBodyBytes < 0) {
      throw new IllegalArgumentException("byte limits must not be negative");
    }
    if (connectTimeout.isNegative()
        || connectTimeout.isZero()
        || timeout.isNegative()
        || timeout.isZero()) {
      throw new IllegalArgumentException("time limits must be longer than zero");
    }
  }
}
