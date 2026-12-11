package org.openfitnessframework.off.evaluator.evaluate;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.eval.EvaluationLimits;
import org.openfitnessframework.off.core.eval.EvaluationPreparation;
import org.openfitnessframework.off.core.eval.Evaluator;
import org.openfitnessframework.off.core.eval.InventoryEntry;
import org.openfitnessframework.off.core.eval.PreparationResult;
import org.openfitnessframework.off.core.eval.PreparedEvaluation;
import org.openfitnessframework.off.core.eval.ReportReason;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.AcceptedTraceEntry;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.DecisionError;
import org.openfitnessframework.off.core.model.EvaluationRequest;
import org.openfitnessframework.off.core.model.EvaluationStatus;
import org.openfitnessframework.off.core.model.ExcludedTraceEntry;
import org.openfitnessframework.off.core.model.FitnessDecision;
import org.openfitnessframework.off.core.model.FitnessProfile;
import org.openfitnessframework.off.core.model.Requirement;
import org.openfitnessframework.off.core.model.RequirementResult;
import org.openfitnessframework.off.core.resolve.ArtifactResolver;
import org.openfitnessframework.off.core.value.Timestamps;
import org.openfitnessframework.off.core.value.Uris;
import org.openfitnessframework.off.evaluator.definition.SupportedSet;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationRecord.DefinitionUse;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationRecord.PolicyEntry;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationRecord.ReportEntry;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationRecord.ReportStatus;
import org.openfitnessframework.off.evaluator.fetch.Allowance;
import org.openfitnessframework.off.evaluator.resolve.PinnedArtifacts;
import org.openfitnessframework.off.evaluator.resolve.ResolutionRecord;
import org.openfitnessframework.off.evaluator.resolve.ResolveResult;
import org.openfitnessframework.off.evaluator.resolve.ResolvedArtifacts;
import org.openfitnessframework.off.evaluator.resolve.Resolver;
import org.openfitnessframework.off.evaluator.resolve.UnusedFile;

/**
 * Evaluates supplied requests (PROJ-7): the {@code decidedAt} rules, the request pinned by the
 * digest of its bytes, the organisation's authorized policies, PROJ-6 resolution and off-core's
 * {@link Evaluator}, and the evaluation record. The clock and the id generator are injected; the
 * evaluation itself uses neither. Thread-safe.
 */
public final class EvaluationService {

  /** The request {@code id} in the decision when the bytes have no absolute-URI {@code id}. */
  public static final String UNREADABLE_REQUEST = "urn:ova:unreadable-request";

  /**
   * Authorized in place of an organisation's empty set (off-core needs at least one); no source
   * holds it, so pinning it gives {@code POLICY_UNAVAILABLE} as well (EC-1).
   */
  static final ArtifactRef NO_POLICY =
      new ArtifactRef("urn:ova:no-authorized-policy", Digests.sha256(new byte[0]));

  /** How far {@code evaluatedAt} may lie after the clock (AC-23). */
  static final long MAX_SKEW_SECONDS = 60;

  /** off-core's limits for reading the request (document size, number of reports). */
  private static final EvaluationLimits LIMITS = EvaluationLimits.DEFAULTS;

  private final Resolver resolver;
  private final EvaluationLimits limits;
  private final PolicyAuthority policies;
  private final SupportedSet definitions;
  private final org.openfitnessframework.off.core.model.Evaluator identity;
  private final Clock clock;
  private final DecisionIds ids;

  /**
   * Creates the service.
   *
   * @param resolver PROJ-6's resolver
   * @param policies the organisations' authorized policies
   * @param definitions the supported definitions
   * @param identity {@code evaluator} of every decision
   * @param clock the clock for {@code decidedAt}
   * @param uuids random UUIDs (version 4) for decision ids
   */
  public EvaluationService(
      Resolver resolver,
      PolicyAuthority policies,
      SupportedSet definitions,
      org.openfitnessframework.off.core.model.Evaluator identity,
      Clock clock,
      Supplier<UUID> uuids) {
    this(resolver, policies, definitions, identity, clock, DecisionIds.random(uuids));
  }

  /**
   * Creates the service with the given source of decision ids.
   *
   * @param resolver PROJ-6's resolver
   * @param policies the organisations' authorized policies
   * @param definitions the supported definitions
   * @param identity {@code evaluator} of every decision
   * @param clock the clock for {@code decidedAt}
   * @param ids the decision ids
   */
  public EvaluationService(
      Resolver resolver,
      PolicyAuthority policies,
      SupportedSet definitions,
      org.openfitnessframework.off.core.model.Evaluator identity,
      Clock clock,
      DecisionIds ids) {
    this.resolver = Objects.requireNonNull(resolver, "resolver");
    // the same total for off-core as for the resolution (AC-47)
    this.limits = LIMITS.withMaxTotalResolvedBytes(resolver.maxTotalBytes());
    this.policies = Objects.requireNonNull(policies, "policies");
    this.definitions = Objects.requireNonNull(definitions, "definitions");
    this.identity = Objects.requireNonNull(identity, "identity");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.ids = Objects.requireNonNull(ids, "ids");
  }

  /**
   * The supported definitions.
   *
   * @return the set
   */
  public SupportedSet definitions() {
    return definitions;
  }

  /**
   * Evaluates one call without a byte budget: for a process that runs a single evaluation (the
   * command line, the conformance adapter).
   *
   * @param input the request, files, organisation and {@code decidedAt}
   * @return the decision with request and record, or why there is none
   */
  public EvaluationResult evaluate(EvaluationInput input) {
    return evaluate(input, Allowance.NONE);
  }

  /**
   * Evaluates one call.
   *
   * @param input the request, files, organisation and {@code decidedAt}
   * @param allowance the evaluation's share of the byte budget; supplied files are already taken
   * @return the decision with request and record, or why there is none
   * @throws EvaluationCapacityException if the byte budget has no room in time
   * @throws RuntimeException the policy store's failure ({@code StoreUnavailableException})
   */
  public EvaluationResult evaluate(EvaluationInput input, Allowance allowance) {
    return evaluate(input, allowance, null);
  }

  /**
   * Evaluates one call and passes the request id to every fetch from the OFC (PROJ-13, AC-9).
   *
   * @param input the request, files, organisation and {@code decidedAt}
   * @param allowance the evaluation's share of the byte budget; supplied files are already taken
   * @param callId the request id of the call, {@code null} for none; never part of the decision
   * @return the decision with request and record, or why there is none
   * @throws EvaluationCapacityException if the byte budget has no room in time
   * @throws RuntimeException the policy store's failure ({@code StoreUnavailableException})
   */
  public EvaluationResult evaluate(
      EvaluationInput input, Allowance allowance, @Nullable String callId) {
    return evaluate(input, allowance, callId, null);
  }

  /**
   * Evaluates one call; for a built request with the evidence-set statement that becomes the first
   * line of {@code limitations} and the deadline the build shares with the resolution (PROJ-11,
   * AC-19, AC-21).
   *
   * @param input the request, files, organisation and {@code decidedAt}
   * @param allowance the evaluation's share of the byte budget; supplied files are already taken
   * @param callId the request id of the call, {@code null} for none; never part of the decision
   * @param evidence the statement and deadline of a built request; {@code null} for a supplied one
   * @return the decision with request and record, or why there is none
   * @throws EvaluationCapacityException if the byte budget has no room in time
   * @throws RuntimeException the policy store's failure ({@code StoreUnavailableException})
   */
  public EvaluationResult evaluate(
      EvaluationInput input,
      Allowance allowance,
      @Nullable String callId,
      @Nullable EvidenceSet evidence) {
    byte[] bytes = input.request();
    Lenient lenient = Lenient.read(bytes);

    Instant decidedAt;
    switch (decidedAt(lenient.evaluatedAt(), input.decidedAt())) {
      case DecidedAt.At at -> decidedAt = at.decidedAt();
      case DecidedAt.Refused refused -> {
        return refused.refusal();
      }
    }
    String statement = evidence == null ? Evaluator.SUBMITTED_ONLY : evidence.statement();
    Instant deadline = evidence == null ? null : evidence.deadline();

    String requestId = input.requestId();
    ArtifactRef requestRef =
        new ArtifactRef(requestId == null ? lenient.id() : requestId, Digests.sha256(bytes));
    String decisionId = ids.next(requestRef.digest());
    byte[] requestJson = lenient.json() ? bytes : null;

    EvaluationRequest request = lenient.request();
    if (request == null) {
      // AC-17: nothing is resolved and no source is asked
      ArtifactResolver onlyRequest =
          ref ->
              ref.equals(requestRef)
                  ? ArtifactResolver.Lookup.found(new java.io.ByteArrayInputStream(bytes))
                  : ArtifactResolver.Lookup.missing("not resolved");
      FitnessDecision decision =
          Evaluator.create(
                  onlyRequest, Set.of(NO_POLICY), definitions.definitions(), limits, identity)
              .evaluate(requestRef, decisionId, decidedAt, statement);
      List<UnusedFile> unused = new ArrayList<>();
      for (byte[] file : input.files()) {
        unused.add(new UnusedFile(Digests.sha256(file), file.length));
      }
      return new EvaluationResult.Decided(
          decision,
          requestJson,
          new EvaluationRecord(List.of(), null, List.of(), new ResolutionRecord(List.of(), unused)),
          0);
    }

    PolicyEntry policy = policies.entry(input.organisation(), request.trustPolicy());
    Set<ArtifactRef> authorized = authorized(input.organisation(), policy);
    ResolveResult resolution =
        resolver.resolve(
            input.organisation(),
            input.files(),
            PinnedArtifacts.of(request),
            allowance,
            callId,
            deadline);
    if (resolution instanceof ResolveResult.Completed completed) {
      long unusedBytes = 0;
      for (UnusedFile file : completed.record().unusedFiles()) {
        unusedBytes += file.size();
      }
      allowance.give(unusedBytes);
      return decide(
          request,
          requestRef,
          bytes,
          requestJson,
          decisionId,
          decidedAt,
          authorized,
          policy,
          completed,
          statement);
    }
    ResolveResult.Limit limit = ((ResolveResult.ResourceLimit) resolution).limit();
    FitnessDecision decision =
        new FitnessDecision(
            decisionId,
            requestRef,
            identity,
            decidedAt,
            EvaluationStatus.ERROR,
            null,
            List.of(),
            List.of(new DecisionError("RESOURCE_LIMIT", limitMessage(limit))),
            List.of(statement, Evaluator.NO_REVOCATION));
    return new EvaluationResult.Decided(
        decision,
        requestJson,
        new EvaluationRecord(notChecked(request), policy, List.of(), null),
        0);
  }

  /**
   * The {@code decidedAt} of an evaluation, or the refusal of PROJ-7 AC-23 to AC-25: a caller's
   * {@code decidedAt} must not be earlier than {@code evaluatedAt}; without one, the clock decides,
   * and an {@code evaluatedAt} more than 60 s after it is refused. A build checks this before it
   * asks the OFC (PROJ-11, AC-5).
   *
   * @param evaluatedAt the request's {@code evaluatedAt}, {@code null} if it has none
   * @param given the caller's {@code decidedAt}, {@code null} for the clock
   * @return the time, or the refusal
   */
  public DecidedAt decidedAt(@Nullable Instant evaluatedAt, @Nullable Instant given) {
    if (given != null) {
      if (evaluatedAt != null && given.isBefore(evaluatedAt)) {
        return new DecidedAt.Refused(new EvaluationResult.DecidedAtBeforeEvaluatedAt());
      }
      return new DecidedAt.At(given);
    }
    Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
    if (evaluatedAt != null && evaluatedAt.isAfter(now)) {
      if (evaluatedAt.isAfter(now.plusSeconds(MAX_SKEW_SECONDS))) {
        return new DecidedAt.Refused(new EvaluationResult.EvaluatedAtInFuture());
      }
      return new DecidedAt.At(evaluatedAt);
    }
    return new DecidedAt.At(now);
  }

  /** The {@code decidedAt} of an evaluation, or why there is none. */
  public sealed interface DecidedAt {
    /**
     * The time of the decision.
     *
     * @param decidedAt whole seconds
     */
    record At(Instant decidedAt) implements DecidedAt {}

    /**
     * The evaluation is refused.
     *
     * @param refusal {@link EvaluationResult.EvaluatedAtInFuture} or {@link
     *     EvaluationResult.DecidedAtBeforeEvaluatedAt}
     */
    record Refused(EvaluationResult refusal) implements DecidedAt {}
  }

  private EvaluationResult decide(
      EvaluationRequest request,
      ArtifactRef requestRef,
      byte[] bytes,
      byte @Nullable [] requestJson,
      String decisionId,
      Instant decidedAt,
      Set<ArtifactRef> authorized,
      PolicyEntry policy,
      ResolveResult.Completed completed,
      String statement) {
    ResolvedArtifacts artifacts = completed.artifacts();
    ArtifactResolver offline = artifacts.resolverWith(requestRef, bytes);
    FitnessDecision decision =
        Evaluator.create(offline, authorized, definitions.definitions(), limits, identity)
            .evaluate(requestRef, decisionId, decidedAt, statement);

    List<ReportEntry> reports = notChecked(request);
    FitnessProfile profile = null;
    if (decision.evaluationStatus() == EvaluationStatus.COMPLETED) {
      PreparationResult prepared =
          EvaluationPreparation.prepare(
              request, offline, authorized, definitions.definitions(), limits);
      if (prepared instanceof PreparedEvaluation p) {
        reports = reports(p.inventory(), decision);
        profile = p.profile();
      }
    }
    if (profile == null) {
      profile = profile(artifacts, request.profile());
    }
    return new EvaluationResult.Decided(
        decision,
        requestJson,
        new EvaluationRecord(reports, policy, definitionsUsed(profile), completed.record()),
        artifacts.totalBytes());
  }

  /**
   * The set off-core authorizes for one evaluation: the organisation's versions and, when the
   * pinned policy is authorized by its digest, its reference exactly as pinned (PROJ-14, AC-1), so
   * that a policy pinned by a location {@code id} decides as under its document {@code id}.
   */
  private Set<ArtifactRef> authorized(String organisation, PolicyEntry policy) {
    Set<ArtifactRef> authorized = policies.authorized(organisation);
    if (policy.state() == EvaluationRecord.PolicyState.AUTHORIZED
        && !authorized.contains(policy.ref())) {
      Set<ArtifactRef> with = new HashSet<>(authorized);
      with.add(policy.ref());
      return with;
    }
    return authorized.isEmpty() ? Set.of(NO_POLICY) : authorized;
  }

  private String limitMessage(ResolveResult.Limit limit) {
    return switch (limit) {
      case TOTAL_BYTES ->
          "evaluation: RESOURCE_LIMIT: the resolved artifacts exceed the total limit of "
              + resolver.maxTotalBytes()
              + " bytes";
      case DEADLINE -> "evaluation: RESOURCE_LIMIT: the resolution did not end before its deadline";
    };
  }

  private static List<ReportEntry> notChecked(EvaluationRequest request) {
    return request.reportResources().stream()
        .map(ref -> new ReportEntry(ref, ReportStatus.NOT_CHECKED, List.of(), null))
        .toList();
  }

  /** AC-31: the inventory, and for applicable reports the trace entries naming their id. */
  static List<ReportEntry> reports(List<InventoryEntry> inventory, FitnessDecision decision) {
    Set<String> accepted = new HashSet<>();
    Map<String, SortedSet<String>> excluded = new TreeMap<>();
    for (RequirementResult result : decision.requirementResults()) {
      for (AcceptedTraceEntry entry : result.acceptedTrace()) {
        accepted.add(entry.report());
      }
      for (ExcludedTraceEntry entry : result.excludedTrace()) {
        excluded.computeIfAbsent(entry.report(), r -> new TreeSet<>()).addAll(entry.reasons());
      }
    }
    List<ReportEntry> reports = new ArrayList<>();
    for (InventoryEntry entry : inventory) {
      reports.add(
          switch (entry) {
            case InventoryEntry.Applicable a -> {
              String id = a.report().id();
              if (accepted.contains(id)) {
                yield new ReportEntry(a.ref(), ReportStatus.ACCEPTED, List.of(), null);
              }
              SortedSet<String> reasons = excluded.get(id);
              yield reasons == null
                  ? new ReportEntry(a.ref(), ReportStatus.IRRELEVANT, List.of(), null)
                  : new ReportEntry(a.ref(), ReportStatus.EXCLUDED, List.copyOf(reasons), null);
            }
            case InventoryEntry.Excluded e ->
                new ReportEntry(e.ref(), ReportStatus.EXCLUDED, codes(e.reasons()), null);
            case InventoryEntry.Quarantined q ->
                new ReportEntry(q.ref(), ReportStatus.EXCLUDED, codes(q.reasons()), null);
            case InventoryEntry.Duplicate d ->
                new ReportEntry(d.ref(), ReportStatus.DUPLICATE, List.of(), d.primary());
          });
    }
    return reports;
  }

  private static List<String> codes(List<ReportReason> reasons) {
    return reasons.stream().map(r -> r.code().specName()).toList();
  }

  private static @Nullable FitnessProfile profile(ResolvedArtifacts artifacts, ArtifactRef ref) {
    Optional<byte[]> bytes = artifacts.bytes(ref);
    if (bytes.isEmpty()) {
      return null;
    }
    Validation<FitnessProfile> parsed = FitnessProfile.read(bytes.get());
    return parsed.isValid() ? parsed.value() : null;
  }

  /** AC-34: distinct definitions of the requirements, sorted by id, then digest value. */
  private List<DefinitionUse> definitionsUsed(@Nullable FitnessProfile profile) {
    if (profile == null) {
      return List.of();
    }
    Set<ArtifactRef> refs =
        new TreeSet<>(
            Comparator.comparing(ArtifactRef::id)
                .thenComparing(r -> r.digest().algorithm())
                .thenComparing(r -> r.digest().value()));
    for (Requirement requirement : profile.requirements()) {
      refs.add(requirement.statement().definition());
    }
    return refs.stream().map(ref -> new DefinitionUse(ref, definitions.support(ref))).toList();
  }

  /**
   * What the request bytes say before off-core reads them: strict JSON or not, {@code id}, {@code
   * evaluatedAt} (AC-23, AC-27), and the request model if step 1 would accept the request itself
   * (AC-17).
   */
  private record Lenient(
      boolean json, String id, @Nullable Instant evaluatedAt, @Nullable EvaluationRequest request) {

    static Lenient read(byte[] bytes) {
      if (bytes.length > LIMITS.documentLimits().maxDocumentBytes()) {
        return new Lenient(false, UNREADABLE_REQUEST, null, null);
      }
      Validation<JsonValue> parsed = OffJson.parse(bytes, LIMITS.documentLimits());
      if (!parsed.isValid()) {
        return new Lenient(false, UNREADABLE_REQUEST, null, null);
      }
      if (!(parsed.value() instanceof JsonObject object)) {
        return new Lenient(true, UNREADABLE_REQUEST, null, null);
      }
      String id = UNREADABLE_REQUEST;
      if (object.get("id").orElse(null) instanceof JsonString s && Uris.isAbsolute(s.value())) {
        id = s.value();
      }
      Instant evaluatedAt = null;
      JsonValue time = object.get("evaluatedAt").orElse(null);
      if (time != null) {
        Validation<Instant> instant = Timestamps.parse(time, "/evaluatedAt");
        evaluatedAt = instant.isValid() ? instant.value() : null;
      }
      Validation<EvaluationRequest> request = EvaluationRequest.read(object);
      EvaluationRequest valid =
          request.isValid()
                  && noExtensions(request.value().requiredExtensions())
                  && request.value().reportResources().size() <= LIMITS.maxReportResources()
              ? request.value()
              : null;
      return new Lenient(true, id, evaluatedAt, valid);
    }

    private static boolean noExtensions(@Nullable List<String> extensions) {
      return extensions == null || extensions.isEmpty();
    }
  }
}
