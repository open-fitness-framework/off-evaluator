package org.openfitnessframework.off.evaluator.policy;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Why an issuer of a policy draft cannot be completed (PROJ-8, AC-19). Any issue fails the whole
 * draft.
 *
 * @param issuer the issuer
 * @param code what went wrong
 * @param cause for {@link Code#JWKS_UNAVAILABLE} and {@link Code#OFC_UNAVAILABLE}: {@code timeout},
 *     {@code connection}, {@code refused} or {@code status}; {@code null} otherwise, and for an OFC
 *     answer that is not the directory's JSON
 * @param status the HTTP status when {@code cause} is {@code status}
 * @param kid the {@code kid} for {@link Code#KID_NOT_FOUND} and {@link Code#DUPLICATE_KID}
 */
public record DraftIssue(
    String issuer,
    Code code,
    @Nullable String cause,
    @Nullable Integer status,
    @Nullable String kid) {

  /** The issue codes, in the order issues of one issuer are listed. */
  public enum Code {
    /** The JWKS could not be fetched. */
    JWKS_UNAVAILABLE,
    /** The JWKS is larger than 256 KiB. */
    JWKS_TOO_LARGE,
    /** The JWKS is not a JSON object with a {@code keys} array of objects. */
    JWKS_INVALID,
    /** A key of the JWKS has a private member; the whole JWKS is refused. */
    JWKS_PRIVATE_KEY,
    /** No usable key is left. */
    NO_USABLE_KEY,
    /** A listed {@code kid} is not among the usable keys. */
    KID_NOT_FOUND,
    /** The draft would take a {@code kid} more than once. */
    DUPLICATE_KID,
    /** {@code from: ofc} without {@code OVA_OFC_BASE_URL}. */
    OFC_NOT_CONFIGURED,
    /** The OFC directory could not be asked, or its answer is not the directory's JSON. */
    OFC_UNAVAILABLE,
    /** The OFC directory does not list the issuer. */
    NOT_IN_OFC_DIRECTORY,
    /** A {@code from: base} issuer that the base does not have. */
    NOT_IN_BASE
  }

  /** Checks that nothing is missing. */
  public DraftIssue {
    Objects.requireNonNull(issuer, "issuer");
    Objects.requireNonNull(code, "code");
  }

  static DraftIssue of(String issuer, Code code) {
    return new DraftIssue(issuer, code, null, null, null);
  }

  static DraftIssue withKid(String issuer, Code code, String kid) {
    return new DraftIssue(issuer, code, null, null, kid);
  }
}
