package org.openfitnessframework.off.evaluator.server.gateway;

import java.math.BigInteger;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.ECFieldFp;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.EllipticCurve;
import java.security.spec.RSAPublicKeySpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;

/**
 * Reads the gateway's JWKS (AC-10): only public EC P-256 keys and public RSA keys of at least 2048
 * bits are used. A JWKS that is not a JSON object with a {@code keys} array, has a key that is not
 * an object, or contains a private key member is refused as a whole. Other keys (other types or
 * curves, short RSA keys, keys without {@code kid}, keys not for signatures) are skipped.
 */
public final class JwksReader {

  /** Least RSA modulus size. */
  static final int MIN_RSA_BITS = 2048;

  /** Members that only private or symmetric keys have. */
  static final Set<String> PRIVATE_MEMBERS = Set.of("d", "p", "q", "dp", "dq", "qi", "oth", "k");

  private static final ECParameterSpec P256 = p256();

  private JwksReader() {}

  /**
   * Reads a JWKS.
   *
   * @param bytes the fetched bytes
   * @return the usable keys, or empty if the JWKS is refused as a whole
   */
  public static Optional<List<GatewayKey>> read(byte[] bytes) {
    Validation<JsonValue> parsed = OffJson.parse(bytes);
    if (!parsed.isValid()
        || !(parsed.value() instanceof JsonObject jwks)
        || !(jwks.get("keys").orElse(null) instanceof JsonArray keys)) {
      return Optional.empty();
    }
    List<GatewayKey> usable = new ArrayList<>();
    for (JsonValue element : keys.elements()) {
      if (!(element instanceof JsonObject jwk)) {
        return Optional.empty();
      }
      for (String member : PRIVATE_MEMBERS) {
        if (jwk.members().containsKey(member)) {
          return Optional.empty();
        }
      }
      key(jwk).ifPresent(usable::add);
    }
    return Optional.of(List.copyOf(usable));
  }

  private static Optional<GatewayKey> key(JsonObject jwk) {
    Optional<String> kid = string(jwk, "kid").filter(k -> !k.isEmpty());
    Optional<String> kty = string(jwk, "kty");
    if (kid.isEmpty() || kty.isEmpty()) {
      return Optional.empty();
    }
    if (jwk.members().containsKey("use") && !string(jwk, "use").orElse("").equals("sig")) {
      return Optional.empty();
    }
    Algorithm algorithm =
        switch (kty.get()) {
          case "EC" -> Algorithm.ES256;
          case "RSA" -> Algorithm.RS256;
          default -> null;
        };
    if (algorithm == null) {
      return Optional.empty();
    }
    if (jwk.members().containsKey("alg")
        && !string(jwk, "alg").orElse("").equals(algorithm.name())) {
      return Optional.empty();
    }
    Optional<PublicKey> key = algorithm == Algorithm.ES256 ? ecKey(jwk) : rsaKey(jwk);
    return key.map(k -> new GatewayKey(kid.get(), algorithm, k));
  }

  private static Optional<PublicKey> ecKey(JsonObject jwk) {
    if (!string(jwk, "crv").orElse("").equals("P-256")) {
      return Optional.empty();
    }
    Optional<byte[]> x = string(jwk, "x").flatMap(Base64Url::decode).filter(b -> b.length == 32);
    Optional<byte[]> y = string(jwk, "y").flatMap(Base64Url::decode).filter(b -> b.length == 32);
    if (x.isEmpty() || y.isEmpty()) {
      return Optional.empty();
    }
    ECPoint point = new ECPoint(new BigInteger(1, x.get()), new BigInteger(1, y.get()));
    if (!onCurve(point)) {
      return Optional.empty();
    }
    try {
      return Optional.of(
          KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(point, P256)));
    } catch (GeneralSecurityException e) {
      return Optional.empty();
    }
  }

  private static Optional<PublicKey> rsaKey(JsonObject jwk) {
    Optional<byte[]> n = string(jwk, "n").flatMap(Base64Url::decode);
    Optional<byte[]> e = string(jwk, "e").flatMap(Base64Url::decode);
    if (n.isEmpty() || e.isEmpty()) {
      return Optional.empty();
    }
    BigInteger modulus = new BigInteger(1, n.get());
    BigInteger exponent = new BigInteger(1, e.get());
    if (modulus.bitLength() < MIN_RSA_BITS
        || exponent.compareTo(BigInteger.ONE) <= 0
        || !exponent.testBit(0)) {
      return Optional.empty();
    }
    try {
      return Optional.of(
          KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(modulus, exponent)));
    } catch (GeneralSecurityException ex) {
      return Optional.empty();
    }
  }

  /** The point is on P-256: y^2 = x^3 + ax + b (mod p), with 0 <= x, y < p. */
  static boolean onCurve(ECPoint point) {
    EllipticCurve curve = P256.getCurve();
    BigInteger p = ((ECFieldFp) curve.getField()).getP();
    BigInteger x = point.getAffineX();
    BigInteger y = point.getAffineY();
    if (x.signum() < 0 || y.signum() < 0 || x.compareTo(p) >= 0 || y.compareTo(p) >= 0) {
      return false;
    }
    BigInteger left = y.multiply(y).mod(p);
    BigInteger right = x.pow(3).add(curve.getA().multiply(x)).add(curve.getB()).mod(p);
    return left.equals(right);
  }

  private static Optional<String> string(JsonObject object, String member) {
    return object
        .get(member)
        .filter(JsonString.class::isInstance)
        .map(v -> ((JsonString) v).value());
  }

  private static ECParameterSpec p256() {
    try {
      AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
      parameters.init(new ECGenParameterSpec("secp256r1"));
      return parameters.getParameterSpec(ECParameterSpec.class);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("P-256 is not available", e);
    }
  }
}
