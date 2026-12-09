package org.openfitnessframework.off.evaluator.policy;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/** Trust policies for tests. Keys are public P-256 keys generated at test time. */
final class TestPolicies {

  static final String POLICY = "https://org.example/policies/main";
  static final String ISSUER_A = "https://a.example/issuer";
  static final String ISSUER_B = "https://b.example/issuer";

  private static final Map<String, String> KEYS = new ConcurrentHashMap<>();

  private TestPolicies() {}

  /** The bytes of the specification's example policy (Appendix A.3), {@code version} "3". */
  static byte[] example() {
    try (InputStream in =
        TestPolicies.class.getResourceAsStream("/spec-examples/appendix-a/trust-policy.json")) {
      return Objects.requireNonNull(in, "example policy").readAllBytes();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** A key entry with a fresh public key per key id (the same within one test run). */
  static String key(String keyId) {
    return "{\"id\":\"" + keyId + "\",\"algorithm\":\"ES256\",\"key\":" + jwk(keyId) + "}";
  }

  /** The public JWK of a key id. */
  static String jwk(String keyId) {
    return KEYS.computeIfAbsent(keyId, k -> generateJwk());
  }

  static String definition(String id, String salt) {
    return "{\"id\":\""
        + id
        + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
        + sha256(id + salt)
        + "\"}}";
  }

  static String definition(String id) {
    return definition(id, "");
  }

  static String issuer(String issuer, List<String> keys, List<String> definitions) {
    return "{\"issuer\":\""
        + issuer
        + "\",\"keys\":["
        + String.join(",", keys)
        + "],\"allowedDefinitions\":["
        + String.join(",", definitions)
        + "]}";
  }

  /** An issuer with one key {@code <issuer>#k1} and one definition. */
  static String issuer(String issuer) {
    return issuer(
        issuer, List.of(key(issuer + "#k1")), List.of(definition("https://defs.example/d1")));
  }

  /** A policy; {@code extra} are further members, e.g. {@code ,"evidenceAccess":"summary"}. */
  static String policyJson(String id, String version, List<String> issuers, String extra) {
    return "{\"specVersion\":\"0.3-draft\",\"type\":\"TrustPolicy\",\"id\":\""
        + id
        + "\",\"version\":\""
        + version
        + "\",\"trustedIssuers\":["
        + String.join(",", issuers)
        + "]"
        + extra
        + "}";
  }

  static byte[] policy(String id, String version, List<String> issuers, String extra) {
    return utf8(policyJson(id, version, issuers, extra));
  }

  /** A small valid policy with issuer A. */
  static byte[] policy(String id, String version) {
    return policy(id, version, List.of(issuer(ISSUER_A)), "");
  }

  static byte[] policy(String version) {
    return policy(POLICY, version);
  }

  static byte[] utf8(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }

  static String sha256(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  static String sha256(String s) {
    return sha256(utf8(s));
  }

  private static String generateJwk() {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
      generator.initialize(new ECGenParameterSpec("secp256r1"));
      ECPublicKey key = (ECPublicKey) generator.generateKeyPair().getPublic();
      return "{\"kty\":\"EC\",\"crv\":\"P-256\",\"x\":\""
          + coordinate(key.getW().getAffineX())
          + "\",\"y\":\""
          + coordinate(key.getW().getAffineY())
          + "\"}";
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String coordinate(BigInteger value) {
    byte[] raw = value.toByteArray();
    byte[] fixed = new byte[32];
    int copy = Math.min(raw.length, 32);
    System.arraycopy(raw, raw.length - copy, fixed, 32 - copy, copy);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(fixed);
  }
}
