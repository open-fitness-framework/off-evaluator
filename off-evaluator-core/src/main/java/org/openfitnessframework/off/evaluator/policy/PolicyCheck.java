package org.openfitnessframework.off.evaluator.policy;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.TrustPolicy;
import org.openfitnessframework.off.core.model.TrustedIssuer;
import org.openfitnessframework.off.evaluator.definition.Support;
import org.openfitnessframework.off.evaluator.definition.SupportedSet;

/**
 * Checks bytes by the rules adding a version applies, without the store's own rules (PROJ-15, AC-3
 * to AC-5): at most {@link StoreInput#MAX_POLICY_BYTES}, then off-core's {@code TrustPolicy} rules.
 * The same reading {@link PolicyStore#add} uses; no database, no network.
 */
public final class PolicyCheck {

  private PolicyCheck() {}

  /** The outcome of a check. */
  public sealed interface Result {}

  /**
   * The store would accept the bytes as a version (unless its own rules refuse it).
   *
   * @param id the policy's {@code id}
   * @param version the policy's {@code version}
   * @param digest SHA-256 of the bytes, lower-case hex
   * @param notes a {@link DraftNote.Code#DEFINITION_NOT_SUPPORTED} note for every allowed
   *     definition the supported definitions do not hold, in policy order; never a reason to refuse
   */
  public record Valid(String id, String version, String digest, List<DraftNote> notes)
      implements Result {
    /** Copies the notes. */
    public Valid {
      Objects.requireNonNull(id, "id");
      Objects.requireNonNull(version, "version");
      Objects.requireNonNull(digest, "digest");
      notes = List.copyOf(notes);
    }
  }

  /**
   * Not a valid {@code TrustPolicy}.
   *
   * @param violations all violations, as when adding
   */
  public record Invalid(List<PolicyViolation> violations) implements Result {
    /** Copies the violations. */
    public Invalid {
      violations = List.copyOf(violations);
    }
  }

  /**
   * More bytes than the store takes; not parsed.
   *
   * @param size the size
   * @param limit the limit
   */
  public record TooLarge(long size, long limit) implements Result {}

  /**
   * Checks bytes.
   *
   * @param bytes the bytes
   * @param definitions the supported definitions to note unsupported allowed definitions against;
   *     {@code null} for no notes
   * @return the outcome
   */
  public static Result check(byte[] bytes, @Nullable SupportedSet definitions) {
    Objects.requireNonNull(bytes, "bytes");
    return switch (PolicyBytes.read(bytes)) {
      case PolicyBytes.TooLarge t -> new TooLarge(t.size(), StoreInput.MAX_POLICY_BYTES);
      case PolicyBytes.Invalid i -> new Invalid(i.violations());
      case PolicyBytes.Valid v ->
          new Valid(
              v.policy().id(), v.policy().version(), v.digest(), notes(v.policy(), definitions));
    };
  }

  private static List<DraftNote> notes(TrustPolicy policy, @Nullable SupportedSet definitions) {
    List<DraftNote> notes = new ArrayList<>();
    if (definitions == null) {
      return notes;
    }
    for (TrustedIssuer issuer : policy.trustedIssuers()) {
      for (ArtifactRef ref : issuer.allowedDefinitions()) {
        if (definitions.support(ref) == Support.UNSUPPORTED) {
          notes.add(DraftNote.notSupported(issuer.issuer(), ref));
        }
      }
    }
    return notes;
  }
}
