package org.openfitnessframework.off.evaluator.build;

import java.time.Instant;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.model.ArtifactRef;

/**
 * A build body after reading, with its defaults filled in (AC-3, AC-4).
 *
 * @param subject the asset binding as given
 * @param assetId the subject's {@code assetId}
 * @param profile the pinned profile; {@code null} when the build names a purpose
 * @param purpose the purpose URI; {@code null} when the build pins a profile
 * @param trustPolicy the named trust policy; {@code null} for open trust and for the command line,
 *     whose policy is a file (AC-29) or generated
 * @param openTrust whether the caller chose open trust ({@code trust: "open"}, PROJ-12 AC-1)
 * @param scope the scope as given, or {@code {"kind": "whole"}}
 * @param evaluatedAt the evaluation instant, whole seconds when it is the default
 * @param id the request {@code id}
 */
public record BuildBody(
    JsonObject subject,
    String assetId,
    @Nullable ArtifactRef profile,
    @Nullable String purpose,
    @Nullable PolicyName trustPolicy,
    boolean openTrust,
    JsonObject scope,
    Instant evaluatedAt,
    String id) {

  /**
   * A body without open trust.
   *
   * @param subject the asset binding as given
   * @param assetId the subject's {@code assetId}
   * @param profile the pinned profile; {@code null} when the build names a purpose
   * @param purpose the purpose URI; {@code null} when the build pins a profile
   * @param trustPolicy the named trust policy; {@code null} for the command line
   * @param scope the scope as given, or {@code {"kind": "whole"}}
   * @param evaluatedAt the evaluation instant
   * @param id the request {@code id}
   */
  public BuildBody(
      JsonObject subject,
      String assetId,
      @Nullable ArtifactRef profile,
      @Nullable String purpose,
      @Nullable PolicyName trustPolicy,
      JsonObject scope,
      Instant evaluatedAt,
      String id) {
    this(subject, assetId, profile, purpose, trustPolicy, false, scope, evaluatedAt, id);
  }

  /**
   * The same body with open trust chosen (the command line's {@code --open-trust}).
   *
   * @return the body with {@code openTrust} and without {@code trustPolicy}
   */
  public BuildBody withOpenTrust() {
    return new BuildBody(subject, assetId, profile, purpose, null, true, scope, evaluatedAt, id);
  }

  /** Checks that exactly one of profile and purpose is given, and no policy with open trust. */
  public BuildBody {
    Objects.requireNonNull(subject, "subject");
    Objects.requireNonNull(assetId, "assetId");
    Objects.requireNonNull(scope, "scope");
    Objects.requireNonNull(evaluatedAt, "evaluatedAt");
    Objects.requireNonNull(id, "id");
    if ((profile == null) == (purpose == null)) {
      throw new IllegalArgumentException("exactly one of profile and purpose");
    }
    if (openTrust && trustPolicy != null) {
      throw new IllegalArgumentException("a trust policy with open trust");
    }
  }
}
