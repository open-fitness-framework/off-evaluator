package org.openfitnessframework.off.evaluator.policy;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.evaluator.fetch.FetchLocation;

/**
 * A checked draft request (PROJ-8, AC-4, AC-5).
 *
 * @param version the draft's {@code version}
 * @param id the policy {@code id}; {@code null} to take the base's
 * @param base digest of the base version, lower-case hex; {@code null} for none
 * @param issuers the trusted issuers in request order
 * @param policyWide the policy-wide members the request names: an empty value for {@code null}
 */
record DraftRequest(
    String version,
    @Nullable String id,
    @Nullable String base,
    List<Issuer> issuers,
    Map<String, Optional<JsonValue>> policyWide) {

  /** The policy-wide members, in the order they are written into a draft. */
  static final List<String> POLICY_WIDE =
      List.of("allowedMethods", "maxAssessmentAgeSeconds", "allowedCoverage", "evidenceAccess");

  DraftRequest {
    Objects.requireNonNull(version, "version");
    issuers = List.copyOf(issuers);
    policyWide = Map.copyOf(policyWide);
  }

  /** Where an issuer's keys come from. */
  enum Source {
    JWKS,
    OFC,
    BASE
  }

  /**
   * One trusted issuer of the request.
   *
   * @param issuer the issuer URI, exactly as given
   * @param source where its keys come from
   * @param jwks where its JWKS is fetched: {@code url} or the issuer URI, without fragment; {@code
   *     null} for {@link Source#BASE}
   * @param kids the listed {@code kid}s; {@code null} for all usable keys
   * @param allowedDefinitions the allowed definitions, in request order
   */
  record Issuer(
      String issuer,
      Source source,
      @Nullable FetchLocation jwks,
      @Nullable List<String> kids,
      List<ArtifactRef> allowedDefinitions) {

    Issuer {
      Objects.requireNonNull(issuer, "issuer");
      Objects.requireNonNull(source, "source");
      kids = kids == null ? null : List.copyOf(kids);
      allowedDefinitions = List.copyOf(allowedDefinitions);
    }
  }
}
