package org.openfitnessframework.off.evaluator.resolve;

import java.util.List;
import java.util.Objects;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.EvaluationRequest;

/**
 * The artifacts a request pins.
 *
 * @param profile the profile
 * @param trustPolicy the trust policy
 * @param reports the reports, in request order; may be empty
 */
public record PinnedArtifacts(
    ArtifactRef profile, ArtifactRef trustPolicy, List<ArtifactRef> reports) {
  /** Checks that nothing is missing. */
  public PinnedArtifacts {
    Objects.requireNonNull(profile, "profile");
    Objects.requireNonNull(trustPolicy, "trustPolicy");
    reports = List.copyOf(reports);
  }

  /**
   * The artifacts an evaluation request pins.
   *
   * @param request the request
   * @return its profile, trust policy and reports
   */
  public static PinnedArtifacts of(EvaluationRequest request) {
    return new PinnedArtifacts(request.profile(), request.trustPolicy(), request.reportResources());
  }
}
