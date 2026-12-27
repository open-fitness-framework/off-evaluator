package org.openfitnessframework.off.evaluator.evaluate;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.ECPublicKey;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.function.UnaryOperator;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.jose.ReportSigner;
import org.openfitnessframework.off.core.jose.SoftwareSigner;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.FitnessReportCredential;

/**
 * The specification's Appendix A with keys generated at test time: the profile and definitions as
 * published, the trust policy with the test issuer's public key, reports signed in the test.
 */
public final class Appendix {

  public static final String ISSUER = "https://validator.example/issuer";
  public static final String STRANGER = "https://stranger.example/issuer";
  public static final String KID = "https://validator.example/issuer#key-1";
  public static final String POLICY_ID = "https://city.example/policies/off";
  public static final String EVALUATED_AT = "2026-11-28T12:00:00Z";

  private static final String DIR = "/spec-examples/appendix-a/";
  private static final String SPEC_X = "_ePJJNc3HSoXfvJAumRUO6Dkm4soGS5wQMU9mfjRd5U";
  private static final String SPEC_Y = "VgToXFMh4gttIryeu2WZJilxNXcnKAIzC7Rv2G6k5Dg";

  public final SoftwareSigner signer;
  public final SoftwareSigner stranger;
  public final byte[] profile = resource("profile.json");
  public final byte[] completeness = resource("definitions/attribute-completeness-1.0.json");
  public final byte[] conformity = resource("definitions/schema-conformity-1.0.json");
  public final byte[] policy;

  public Appendix() {
    KeyPair trusted = keyPair();
    signer = SoftwareSigner.fromPkcs8(trusted.getPrivate().getEncoded());
    stranger = SoftwareSigner.fromPkcs8(keyPair().getPrivate().getEncoded());
    ECPublicKey key = (ECPublicKey) trusted.getPublic();
    policy =
        text(resource("trust-policy.json"))
            .replace(SPEC_X, coordinate(key.getW().getAffineX().toByteArray()))
            .replace(SPEC_Y, coordinate(key.getW().getAffineY().toByteArray()))
            .getBytes(StandardCharsets.UTF_8);
  }

  public ArtifactRef profileRef() {
    return new ArtifactRef(
        "https://profiles.example.org/building-heights/1.0.0.json", sha(profile));
  }

  public ArtifactRef policyRef() {
    return new ArtifactRef(POLICY_ID, sha(policy));
  }

  /** A second version of the policy (another {@code version}), e.g. to retire one. */
  public byte[] policyVersion(String version) {
    return text(policy)
        .replace("\"version\": \"3\"", "\"version\": \"" + version + "\"")
        .getBytes(StandardCharsets.UTF_8);
  }

  /**
   * The Appendix A report with another {@code id} and height-completeness details.
   *
   * @param id the payload {@code id}
   * @param present {@code presentRecords}
   * @param eligible {@code eligibleRecords}
   * @param value the measured value
   * @param signer who signs it; any other than {@link #signer} signs as {@link #STRANGER}
   * @return the JWS bytes
   */
  public byte[] report(
      String id, String present, String eligible, String value, SoftwareSigner signer) {
    String json =
        text(resource("report.credential.json"))
            .replace("https://validator.example/reports/2026-0042", id)
            .replace("\"presentRecords\": \"987\"", "\"presentRecords\": \"" + present + "\"")
            .replace("\"eligibleRecords\": \"1000\"", "\"eligibleRecords\": \"" + eligible + "\"")
            .replace("\"value\": \"0.987\"", "\"value\": \"" + value + "\"");
    if (signer != this.signer) {
      // another issuer, which the policy does not name
      json = json.replace("\"issuer\": \"" + ISSUER + "\"", "\"issuer\": \"" + STRANGER + "\"");
    }
    FitnessReportCredential credential =
        FitnessReportCredential.read(json.getBytes(StandardCharsets.UTF_8)).value();
    return ReportSigner.sign(credential, KID, signer);
  }

  /**
   * The Appendix A report with another {@code id} and an edited text, signed by the trusted key.
   *
   * @param id the payload {@code id}
   * @param edit changes the credential's JSON text
   * @return the JWS bytes
   */
  public byte[] report(String id, UnaryOperator<String> edit) {
    String json =
        edit.apply(
            text(resource("report.credential.json"))
                .replace("https://validator.example/reports/2026-0042", id));
    FitnessReportCredential credential =
        FitnessReportCredential.read(json.getBytes(StandardCharsets.UTF_8)).value();
    return ReportSigner.sign(credential, KID, signer);
  }

  /** The Appendix A report, signed by the trusted key. */
  public byte[] report(String id) {
    return report(id, "987", "1000", "0.987", signer);
  }

  /**
   * An issuer key for open trust (PROJ-12), made at test time: its key pair and its JWK.
   *
   * @param kid the key's {@code kid}
   * @param pair the key pair
   * @param signer signs with the private key
   */
  public record IssuerKey(String kid, KeyPair pair, SoftwareSigner signer) {
    /**
     * A fresh EC P-256 key.
     *
     * @param kid its {@code kid}
     * @return the key
     */
    public static IssuerKey of(String kid) {
      KeyPair pair = keyPair();
      return new IssuerKey(kid, pair, SoftwareSigner.fromPkcs8(pair.getPrivate().getEncoded()));
    }

    /**
     * The public JWK with {@code kid}, {@code alg} {@code ES256} and {@code use} {@code sig}.
     *
     * @return the JSON object
     */
    public String jwk() {
      ECPublicKey key = (ECPublicKey) pair.getPublic();
      return "{\"kty\":\"EC\",\"crv\":\"P-256\",\"x\":\""
          + x()
          + "\",\"y\":\""
          + coordinate(key.getW().getAffineY().toByteArray())
          + "\",\"kid\":\""
          + kid
          + "\",\"alg\":\"ES256\",\"use\":\"sig\"}";
    }

    /**
     * The base64url {@code x} coordinate.
     *
     * @return the coordinate
     */
    public String x() {
      return coordinate(((ECPublicKey) pair.getPublic()).getW().getAffineX().toByteArray());
    }

    /**
     * The base64url {@code y} coordinate.
     *
     * @return the coordinate
     */
    public String y() {
      return coordinate(((ECPublicKey) pair.getPublic()).getW().getAffineY().toByteArray());
    }
  }

  /**
   * The Appendix A report with another {@code id}, issued by the given issuer and signed with the
   * given key (open trust, PROJ-12).
   *
   * @param id the payload {@code id}
   * @param issuer the credential's {@code issuer}
   * @param key the key that signs, named by its {@code kid}
   * @return the JWS bytes
   */
  public byte[] report(String id, String issuer, IssuerKey key) {
    String json =
        text(resource("report.credential.json"))
            .replace("https://validator.example/reports/2026-0042", id)
            .replace("\"issuer\": \"" + ISSUER + "\"", "\"issuer\": \"" + issuer + "\"");
    FitnessReportCredential credential =
        FitnessReportCredential.read(json.getBytes(StandardCharsets.UTF_8)).value();
    return ReportSigner.sign(credential, key.kid(), key.signer());
  }

  /** A request of Appendix A pinning the given policy and reports. */
  public byte[] request(ArtifactRef policy, List<ArtifactRef> reports) {
    StringBuilder list = new StringBuilder();
    for (ArtifactRef report : reports) {
      if (list.length() > 0) {
        list.append(',');
      }
      list.append(ref(report));
    }
    return ("{\"specVersion\":\"0.3-draft\",\"type\":\"EvaluationRequest\","
            + "\"id\":\"https://city.example/evaluations/2026-11-28-1\","
            + "\"subject\":{\"assetId\":\"https://data.city.example/buildings\","
            + "\"representationId\":\"https://data.city.example/buildings/geopackage\","
            + "\"snapshotId\":\"https://data.city.example/buildings/snapshots/2026-11-01\","
            + "\"digestKind\":\"content\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":"
            + "\"94cb6a728b545adccb461ebb4f34088002a6dd57160f4e8203c07e1f11ad0df6\"}},"
            + "\"scope\":{\"kind\":\"whole\"},"
            + "\"purpose\":\"https://purposes.example.org/3d-city-model\","
            + "\"profile\":"
            + ref(profileRef())
            + ",\"trustPolicy\":"
            + ref(policy)
            + ",\"evaluatedAt\":\""
            + EVALUATED_AT
            + "\",\"reportResources\":["
            + list
            + "]}")
        .getBytes(StandardCharsets.UTF_8);
  }

  public static ArtifactRef ref(String id, byte[] bytes) {
    return new ArtifactRef(id, sha(bytes));
  }

  public static org.openfitnessframework.off.core.model.Digest sha(byte[] bytes) {
    return Digests.sha256(bytes);
  }

  private static String ref(ArtifactRef ref) {
    return "{\"id\":\""
        + ref.id()
        + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
        + ref.digest().value()
        + "\"}}";
  }

  private static String text(byte[] bytes) {
    return new String(bytes, StandardCharsets.UTF_8);
  }

  private static String coordinate(byte[] signed) {
    byte[] fixed = new byte[32];
    int copy = Math.min(32, signed.length);
    System.arraycopy(signed, signed.length - copy, fixed, 32 - copy, copy);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(fixed);
  }

  private static KeyPair keyPair() {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
      generator.initialize(256);
      return generator.generateKeyPair();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  static byte[] resource(String name) {
    try (InputStream in = Appendix.class.getResourceAsStream(DIR + name)) {
      return Objects.requireNonNull(in, name).readAllBytes();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
