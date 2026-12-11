package org.openfitnessframework.off.evaluator.e2e;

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
import org.openfitnessframework.off.core.jose.ReportSigner;
import org.openfitnessframework.off.core.jose.SoftwareSigner;
import org.openfitnessframework.off.core.model.FitnessReportCredential;

/**
 * The specification's Appendix A with keys generated at test time: the profile as published, the
 * trust policy with the test issuer's public key, reports signed in the test. The definitions the
 * policy pins are the ones mounted from {@code deploy/test-definitions/}. No key is committed.
 */
final class E2eAppendix {

  static final String ISSUER = "https://validator.example/issuer";
  static final String STRANGER = "https://stranger.example/issuer";
  static final String KID = "https://validator.example/issuer#key-1";
  static final String POLICY_ID = "https://city.example/policies/off";
  static final String PROFILE_ID = "https://profiles.example.org/building-heights/1.0.0.json";
  static final String EVALUATED_AT = "2026-11-28T12:00:00Z";

  private static final String DIR = "/spec-examples/appendix-a/";
  private static final String SPEC_X = "_ePJJNc3HSoXfvJAumRUO6Dkm4soGS5wQMU9mfjRd5U";
  private static final String SPEC_Y = "VgToXFMh4gttIryeu2WZJilxNXcnKAIzC7Rv2G6k5Dg";
  private static final String REPORT_ID = "https://validator.example/reports/2026-0042";

  final SoftwareSigner signer;
  final SoftwareSigner stranger;
  final byte[] profile = resource("profile.json");
  final byte[] policy;
  private final String credential = text(resource("report.credential.json"));

  E2eAppendix() {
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

  /** Another version of the policy (another {@code version}), e.g. to retire it. */
  byte[] policyVersion(String version) {
    return text(policy)
        .replace("\"version\": \"3\"", "\"version\": \"" + version + "\"")
        .getBytes(StandardCharsets.UTF_8);
  }

  /** The Appendix A report with another {@code id}, signed by the trusted key. */
  byte[] report(String id) {
    return report(id, "0.987", signer, "");
  }

  /**
   * The Appendix A report with another {@code id} and measured value.
   *
   * @param id the payload {@code id}
   * @param value the measured height completeness (987 of 1000 records is {@code 0.987})
   * @param signer who signs it; any other than {@link #signer} signs as {@link #STRANGER}
   * @param evidence more evidence entries, each starting with a comma, or empty
   * @return the JWS bytes
   */
  byte[] report(String id, String value, SoftwareSigner signer, String evidence) {
    return report(id, value, signer, evidence, signer == this.signer ? ISSUER : STRANGER, KID);
  }

  /**
   * The Appendix A report under another issuer, signed with the given key id (PROJ-12).
   *
   * @param id the payload {@code id}
   * @param signer who signs it
   * @param evidence more evidence entries, each starting with a comma, or empty
   * @param issuer the payload {@code issuer}
   * @param kid the key id in the header
   * @return the JWS bytes
   */
  byte[] report(
      String id, String value, SoftwareSigner signer, String evidence, String issuer, String kid) {
    String json =
        credential
            .replace(REPORT_ID, id)
            .replace("\"value\": \"0.987\"", "\"value\": \"" + value + "\"")
            .replace(
                "\"role\": \"log\"\n        }\n      ]",
                "\"role\": \"log\"\n        }" + evidence + "\n      ]")
            .replace("\"issuer\": \"" + ISSUER + "\"", "\"issuer\": \"" + issuer + "\"");
    FitnessReportCredential parsed =
        FitnessReportCredential.read(json.getBytes(StandardCharsets.UTF_8)).value();
    return ReportSigner.sign(parsed, kid, signer);
  }

  /**
   * A report of about {@code bytes} bytes made of many evidence entries of ordinary size (one per
   * file of the assessment run), signed by the given signer.
   */
  byte[] largeReport(String id, int bytes, SoftwareSigner signer) {
    return largeReport(id, bytes, signer, signer == this.signer ? ISSUER : STRANGER, KID);
  }

  /** A report of about {@code bytes} bytes under the given issuer and key id (PROJ-12). */
  byte[] largeReport(String id, int bytes, SoftwareSigner signer, String issuer, String kid) {
    StringBuilder evidence = new StringBuilder(bytes);
    // the JWS payload is base64url: 3 bytes become 4
    int target = bytes / 4 * 3 - credential.length();
    String digest = "d7bf8740399c712b1adb9c4edfde16a921507c34fa815f03ea9538e486039ee9";
    for (int n = 0; evidence.length() < target; n++) {
      String file = "https://validator.example/runs/8812/files/" + n + ".json";
      evidence
          .append(",{\"id\":\"file-")
          .append(n)
          .append("\",\"resource\":{\"id\":\"")
          .append(file)
          .append("\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\"")
          .append(digest)
          .append("\"}},\"href\":\"")
          .append(file)
          .append("\",\"mediaType\":\"application/json\",\"role\":\"log\"}");
    }
    return report(id, "0.987", signer, evidence.toString(), issuer, kid);
  }

  /** An Appendix A request pinning the given policy, profile and reports. */
  static byte[] request(String policyHex, String profileHex, List<String> reports) {
    StringBuilder list = new StringBuilder();
    for (String report : reports) {
      if (list.length() > 0) {
        list.append(',');
      }
      list.append(report);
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
            + ref(PROFILE_ID, profileHex)
            + ",\"trustPolicy\":"
            + ref(POLICY_ID, policyHex)
            + ",\"evaluatedAt\":\""
            + EVALUATED_AT
            + "\",\"reportResources\":["
            + list
            + "]}")
        .getBytes(StandardCharsets.UTF_8);
  }

  /** An artifact reference as JSON. */
  static String ref(String id, String hex) {
    return "{\"id\":\""
        + id
        + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
        + hex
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

  private static byte[] resource(String name) {
    try (InputStream in = E2eAppendix.class.getResourceAsStream(DIR + name)) {
      return Objects.requireNonNull(in, name).readAllBytes();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
