package org.openfitnessframework.off.evaluator.evaluate;

import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.evaluator.definition.Support;
import org.openfitnessframework.off.evaluator.policy.PolicyKind;
import org.openfitnessframework.off.evaluator.resolve.ResolutionRecord;

/**
 * What happened in one evaluation (AC-31 to AC-36): every report, the pinned policy's state, the
 * definitions the profile uses, and PROJ-6's resolution record. It holds no URL, token, file name,
 * artifact bytes or policy content.
 *
 * @param reports one per {@code reportResources} entry, in request order; empty for a request that
 *     is not valid
 * @param trustPolicy the pinned policy and its state; {@code null} for a request that is not valid
 * @param definitions the distinct definitions of the profile's requirements, sorted; empty unless
 *     the profile was resolved and valid
 * @param resolution PROJ-6's record; {@code null} when a limit ended the resolution
 */
public record EvaluationRecord(
    List<ReportEntry> reports,
    @Nullable PolicyEntry trustPolicy,
    List<DefinitionUse> definitions,
    @Nullable ResolutionRecord resolution) {

  /** Copies the lists. */
  public EvaluationRecord {
    reports = List.copyOf(reports);
    definitions = List.copyOf(definitions);
  }

  /** The status of a report (AC-31, AC-32). */
  public enum ReportStatus {
    /** At least one accepted trace entry names it. */
    ACCEPTED("accepted"),
    /** Excluded or quarantined before matching, or only excluded trace entries name it. */
    EXCLUDED("excluded"),
    /** Counted once as a duplicate of another entry. */
    DUPLICATE("duplicate"),
    /** Applicable, but no trace entry names it. */
    IRRELEVANT("irrelevant"),
    /** The evaluation ended before reports were checked. */
    NOT_CHECKED("not-checked");

    private final String apiName;

    ReportStatus(String apiName) {
      this.apiName = apiName;
    }

    /**
     * The name in the API.
     *
     * @return e.g. {@code not-checked}
     */
    public String apiName() {
      return apiName;
    }
  }

  /** The state of the pinned trust policy in the caller's organisation (AC-33). */
  public enum PolicyState {
    /** A version that is not retired. */
    AUTHORIZED("authorized"),
    /** A retired version. */
    RETIRED("retired"),
    /** No version of the organisation has that {@code id} and digest. */
    NOT_IN_STORE("not-in-store");

    private final String apiName;

    PolicyState(String apiName) {
      this.apiName = apiName;
    }

    /**
     * The name in the API.
     *
     * @return e.g. {@code not-in-store}
     */
    public String apiName() {
      return apiName;
    }
  }

  /**
   * One {@code reportResources} entry.
   *
   * @param ref the entry as in the request
   * @param status its status
   * @param reasons the reason codes of an excluded report; otherwise empty
   * @param duplicateOf the entry that carries the state of a duplicate; otherwise {@code null}
   */
  public record ReportEntry(
      ArtifactRef ref,
      ReportStatus status,
      List<String> reasons,
      @Nullable ArtifactRef duplicateOf) {
    /** Checks that nothing is missing. */
    public ReportEntry {
      Objects.requireNonNull(ref, "ref");
      Objects.requireNonNull(status, "status");
      reasons = List.copyOf(reasons);
    }
  }

  /**
   * The pinned trust policy.
   *
   * @param ref its {@code id} and digest
   * @param state its state
   * @param kind how the version entered the organisation's store (PROJ-12, AC-15); {@code null}
   *     when it is not a version of the organisation (not in the store, or a file)
   */
  public record PolicyEntry(ArtifactRef ref, PolicyState state, @Nullable PolicyKind kind) {
    /** Checks that nothing is missing. */
    public PolicyEntry {
      Objects.requireNonNull(ref, "ref");
      Objects.requireNonNull(state, "state");
    }

    /**
     * An entry without a kind.
     *
     * @param ref its {@code id} and digest
     * @param state its state
     */
    public PolicyEntry(ArtifactRef ref, PolicyState state) {
      this(ref, state, null);
    }
  }

  /**
   * A definition the profile uses.
   *
   * @param ref its {@code id} and digest
   * @param support how this OVA supports it
   */
  public record DefinitionUse(ArtifactRef ref, Support support) {
    /** Checks that nothing is missing. */
    public DefinitionUse {
      Objects.requireNonNull(ref, "ref");
      Objects.requireNonNull(support, "support");
    }
  }
}
