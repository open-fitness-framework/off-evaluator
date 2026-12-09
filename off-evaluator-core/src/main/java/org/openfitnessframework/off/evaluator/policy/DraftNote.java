package org.openfitnessframework.off.evaluator.policy;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.ArtifactRef;

/**
 * A note on a policy draft (PROJ-8, AC-17): something the administrator should check before
 * publishing. No note stops a draft.
 *
 * @param issuer the issuer it concerns; {@code null} for {@link Code#VERSION_IN_USE}
 * @param code what it is about
 * @param kid the key's {@code kid}, for a key note on a key that has one
 * @param position the key's position in the JWKS {@code keys} array (from 0), for a key note on a
 *     key without a {@code kid}
 * @param definition the definition, for {@link Code#DEFINITION_NOT_SUPPORTED}
 */
public record DraftNote(
    @Nullable String issuer,
    Code code,
    @Nullable String kid,
    @Nullable Integer position,
    @Nullable ArtifactRef definition) {

  /** The note codes, in the order notes of one issuer are listed (AC-18). */
  public enum Code {
    /** A key left out: not a public EC key on P-256 that off-core accepts. */
    KEY_NOT_P256,
    /** A key left out: no {@code kid}. */
    KEY_WITHOUT_KID,
    /** A key left out: its {@code kid} is not an absolute {@code https} URI. */
    KEY_KID_NOT_HTTPS,
    /** A key left out: {@code alg} other than {@code ES256}. */
    KEY_ALG_NOT_ES256,
    /** A key left out: {@code use} other than {@code sig}. */
    KEY_USE_NOT_SIG,
    /** A key taken for a {@code from: ofc} issuer whose {@code kid} the directory does not list. */
    KEY_NOT_SEEN_IN_OFC,
    /** An allowed definition that is not among this OVA's supported definitions. */
    DEFINITION_NOT_SUPPORTED,
    /**
     * The organisation already stores a version with the draft's {@code id} and {@code version}.
     */
    VERSION_IN_USE
  }

  /** Checks that nothing is missing. */
  public DraftNote {
    Objects.requireNonNull(code, "code");
  }

  static DraftNote leftOut(String issuer, Code code, @Nullable String kid, int position) {
    return kid != null
        ? new DraftNote(issuer, code, kid, null, null)
        : new DraftNote(issuer, code, null, position, null);
  }

  static DraftNote notSeen(String issuer, String kid) {
    return new DraftNote(issuer, Code.KEY_NOT_SEEN_IN_OFC, kid, null, null);
  }

  static DraftNote notSupported(String issuer, ArtifactRef definition) {
    return new DraftNote(issuer, Code.DEFINITION_NOT_SUPPORTED, null, null, definition);
  }

  static DraftNote versionInUse() {
    return new DraftNote(null, Code.VERSION_IN_USE, null, null, null);
  }
}
