package org.openfitnessframework.off.evaluator.server;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Trust policies for the API tests; the trusted issuer key is a public key made at test time. */
public final class TestPolicies {

  private static final String JWK = publicJwk();

  private TestPolicies() {}

  /** A valid policy; {@code extra} are further members, e.g. {@code ,"evidenceAccess":"full"}. */
  public static String json(String id, String version, String extra) {
    return "{\"specVersion\":\"0.3-draft\",\"type\":\"TrustPolicy\",\"id\":\""
        + id.replace("\\", "\\\\").replace("\"", "\\\"")
        + "\",\"version\":\""
        + version
        + "\",\"trustedIssuers\":[{\"issuer\":\"https://a.example/issuer\",\"keys\":[{\"id\":"
        + "\"https://a.example/issuer#k1\",\"algorithm\":\"ES256\",\"key\":"
        + JWK
        + "}],\"allowedDefinitions\":[{\"id\":\"https://defs.example/d1\",\"digest\":"
        + "{\"algorithm\":\"sha-256\",\"value\":\""
        + sha256("https://defs.example/d1")
        + "\"}}]}]"
        + extra
        + "}";
  }

  public static byte[] bytes(String id, String version) {
    return json(id, version, "").getBytes(StandardCharsets.UTF_8);
  }

  public static byte[] bytes(String id, String version, String extra) {
    return json(id, version, extra).getBytes(StandardCharsets.UTF_8);
  }

  public static String sha256(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  public static String sha256(String text) {
    return sha256(text.getBytes(StandardCharsets.UTF_8));
  }

  private static String publicJwk() {
    try {
      ECKey key = new ECKeyGenerator(Curve.P_256).generate();
      return "{\"kty\":\"EC\",\"crv\":\"P-256\",\"x\":\""
          + key.getX()
          + "\",\"y\":\""
          + key.getY()
          + "\"}";
    } catch (JOSEException e) {
      throw new IllegalStateException(e);
    }
  }
}
