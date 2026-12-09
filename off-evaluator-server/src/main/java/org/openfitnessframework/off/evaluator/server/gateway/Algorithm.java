package org.openfitnessframework.off.evaluator.server.gateway;

import java.util.Optional;

/** The token algorithms the OVA accepts. */
public enum Algorithm {
  /** ECDSA with P-256 and SHA-256; the signature is 64 bytes (R and S). */
  ES256("EC", "SHA256withECDSAinP1363Format"),
  /** RSASSA-PKCS1-v1_5 with SHA-256, keys of at least 2048 bits. */
  RS256("RSA", "SHA256withRSA");

  private final String keyType;
  private final String jcaName;

  Algorithm(String keyType, String jcaName) {
    this.keyType = keyType;
    this.jcaName = jcaName;
  }

  /**
   * Returns the JWK {@code kty} of keys for this algorithm.
   *
   * @return {@code EC} or {@code RSA}
   */
  public String keyType() {
    return keyType;
  }

  String jcaName() {
    return jcaName;
  }

  /**
   * Returns the algorithm with the given JOSE name.
   *
   * @param name e.g. {@code ES256}
   * @return the algorithm; empty for every other name, e.g. {@code none} or {@code HS256}
   */
  public static Optional<Algorithm> fromName(String name) {
    for (Algorithm algorithm : values()) {
      if (algorithm.name().equals(name)) {
        return Optional.of(algorithm);
      }
    }
    return Optional.empty();
  }
}
