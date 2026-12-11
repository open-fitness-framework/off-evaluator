package org.openfitnessframework.off.evaluator.build;

import java.util.List;
import java.util.Objects;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationResult;
import org.openfitnessframework.off.evaluator.resolve.AskedSource;

/** The end of one build: a decision, or the refusal that prevented a complete request. */
public sealed interface BuildOutcome {

  /**
   * The built request was evaluated (also an evaluation error).
   *
   * @param decided the decision, the built request's bytes and PROJ-7's record
   * @param discovery what the search found (AC-24)
   */
  record Decided(EvaluationResult.Decided decided, DiscoveryRecord discovery)
      implements BuildOutcome {
    /** Checks that nothing is missing. */
    public Decided {
      Objects.requireNonNull(decided, "decided");
      Objects.requireNonNull(discovery, "discovery");
    }
  }

  /**
   * The body, the profile or the built request is not valid ({@code 422 BUILD_INVALID}).
   *
   * @param violations every issue
   */
  record Invalid(List<BuildViolation> violations) implements BuildOutcome {
    /** Copies the list. */
    public Invalid {
      violations = List.copyOf(violations);
    }
  }

  /** {@code evaluatedAt} more than 60 s after the clock ({@code 422 EVALUATED_AT_IN_FUTURE}). */
  record EvaluatedAtInFuture() implements BuildOutcome {}

  /** {@code decidedAt} before {@code evaluatedAt} ({@code 422 DECIDED_AT_BEFORE_EVALUATED_AT}). */
  record DecidedAtBeforeEvaluatedAt() implements BuildOutcome {}

  /** No OFC is configured ({@code 503 OFC_NOT_CONFIGURED}). */
  record OfcNotConfigured() implements BuildOutcome {}

  /** The organisation holds no such policy version ({@code 422 POLICY_NOT_FOUND}). */
  record PolicyNotFound() implements BuildOutcome {}

  /** The named policy version is retired ({@code 422 POLICY_RETIRED}). */
  record PolicyRetired() implements BuildOutcome {}

  /**
   * No source holds the profile, or no profile serves the purpose ({@code 422 PROFILE_NOT_FOUND}).
   *
   * @param asked every source asked and its answer; empty when the purpose found nothing
   */
  record ProfileNotFound(List<AskedSource> asked) implements BuildOutcome {
    /** Copies the list. */
    public ProfileNotFound {
      asked = List.copyOf(asked);
    }
  }

  /**
   * More than one profile serves the purpose ({@code 422 PROFILE_AMBIGUOUS}).
   *
   * @param versions every listed profile, sorted by {@code id}, then digest value
   */
  record ProfileAmbiguous(List<OfcDiscovery.ListedProfile> versions) implements BuildOutcome {
    /** Copies the list. */
    public ProfileAmbiguous {
      versions = List.copyOf(versions);
    }
  }

  /**
   * The OFC could not be asked, a page failed, or the deadline passed during discovery ({@code 503
   * OFC_UNAVAILABLE}).
   *
   * @param cause why, for the log; never shown to the caller
   */
  record OfcUnavailable(String cause) implements BuildOutcome {
    /** Checks that nothing is missing. */
    public OfcUnavailable {
      Objects.requireNonNull(cause, "cause");
    }
  }
}
