package org.openfitnessframework.off.evaluator.build;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.OffCore;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.Violation;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.EvaluationRequest;
import org.openfitnessframework.off.core.model.FitnessProfile;
import org.openfitnessframework.off.core.model.Requirement;
import org.openfitnessframework.off.core.model.TrustPolicy;
import org.openfitnessframework.off.core.value.Timestamps;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationInput;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationResult;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationService;
import org.openfitnessframework.off.evaluator.evaluate.EvidenceSet;
import org.openfitnessframework.off.evaluator.fetch.Allowance;
import org.openfitnessframework.off.evaluator.observe.CoreMetrics;
import org.openfitnessframework.off.evaluator.policy.OpenTrust;
import org.openfitnessframework.off.evaluator.resolve.Answer;
import org.openfitnessframework.off.evaluator.resolve.AskedSource;
import org.openfitnessframework.off.evaluator.resolve.Resolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Builds an evaluation request through OFC discovery and evaluates it (PROJ-11): the {@code
 * decidedAt} rules, the trust policy, the profile (pinned or found by purpose), the reports the OFC
 * lists for the asset up to {@code evaluatedAt}, the request as JCS bytes checked with off-core's
 * readers, and PROJ-7's evaluation with the discovery line as the evidence-set statement. Nothing
 * is stored. Thread-safe.
 */
public final class RequestBuilder {

  /** The discovery line (AC-21), before the asset id. */
  static final String LINE_START =
      "Evidence set discovered by the evaluator: every report the deployment's OFF Catalogue"
          + " listed for assetId ";

  /** The discovery line, between the asset id and {@code searchedAt}. */
  static final String LINE_AT = " at ";

  /** The discovery line, after {@code searchedAt}. */
  static final String LINE_END =
      ", withdrawn reports included, with validFrom at or before evaluatedAt; no other source was"
          + " searched";

  /** The end of the discovery line when the search stopped (AC-17). */
  static final String LINE_STOPPED = "; the search stopped after more than 10,000 reports.";

  /** The sentence that follows the discovery line in an open-trust build (PROJ-12, AC-14). */
  public static final String OPEN_TRUST_SENTENCE =
      " Open trust: no curated trust policy was applied; every issuer of these reports with a"
          + " usable EC P-256 key was trusted for the profile's definitions.";

  /** Refused, in the open-trust event and metrics (PROJ-12, AC-21). */
  static final String REFUSED = "refused";

  /** Stands in for the generated policy while the request is checked before discovery. */
  static final ArtifactRef OPEN_TRUST_PLACEHOLDER =
      new ArtifactRef(OpenTrust.POLICY_ID, Digests.sha256(new byte[0]));

  private static final Logger LOG = LoggerFactory.getLogger(RequestBuilder.class);

  private final EvaluationService service;
  private final Resolver resolver;
  private final BuildPolicies policies;
  private final @Nullable OfcDiscovery discovery;
  private final Clock clock;
  private final @Nullable OpenTrust openTrust;
  private final OpenTrustPolicies generated;
  private final CoreMetrics metrics;

  /**
   * Creates the builder.
   *
   * @param service PROJ-7's evaluation
   * @param resolver PROJ-6's resolver, the same the service uses
   * @param policies where the pinned trust policy comes from
   * @param discovery the OFC search; {@code null} without {@code OVA_OFC_BASE_URL}
   * @param clock starts the deadline
   */
  public RequestBuilder(
      EvaluationService service,
      Resolver resolver,
      BuildPolicies policies,
      @Nullable OfcDiscovery discovery,
      Clock clock) {
    this(
        service,
        resolver,
        policies,
        discovery,
        clock,
        null,
        (organisation, sub, policy) -> {
          throw new IllegalStateException("no open trust");
        },
        CoreMetrics.NONE);
  }

  /**
   * Creates the builder with open trust (PROJ-12).
   *
   * @param service PROJ-7's evaluation
   * @param resolver PROJ-6's resolver, the same the service uses
   * @param policies where a named trust policy comes from
   * @param discovery the OFC search; {@code null} without {@code OVA_OFC_BASE_URL}
   * @param clock starts the deadline
   * @param openTrust generates open-trust policies; {@code null} refuses open trust
   * @param generated where a generated policy is kept; its versions must then be authorized and
   *     resolvable for the service
   * @param metrics receives each open-trust build's outcome
   */
  public RequestBuilder(
      EvaluationService service,
      Resolver resolver,
      BuildPolicies policies,
      @Nullable OfcDiscovery discovery,
      Clock clock,
      @Nullable OpenTrust openTrust,
      OpenTrustPolicies generated,
      CoreMetrics metrics) {
    this.service = Objects.requireNonNull(service, "service");
    this.resolver = Objects.requireNonNull(resolver, "resolver");
    this.policies = Objects.requireNonNull(policies, "policies");
    this.discovery = discovery;
    this.clock = Objects.requireNonNull(clock, "clock");
    this.openTrust = openTrust;
    this.generated = Objects.requireNonNull(generated, "generated");
    this.metrics = Objects.requireNonNull(metrics, "metrics");
  }

  /**
   * The discovery line (AC-21).
   *
   * @param assetId the asset searched
   * @param searchedAt when the first report page was asked, whole seconds
   * @param stopped whether the search stopped after more than 10,000 reports (AC-17)
   * @return the line
   */
  public static String discoveryLine(String assetId, Instant searchedAt, boolean stopped) {
    return LINE_START
        + assetId
        + LINE_AT
        + Timestamps.format(searchedAt)
        + LINE_END
        + (stopped ? LINE_STOPPED : ".");
  }

  /**
   * Builds and evaluates.
   *
   * @param body the build body
   * @param organisation the caller's organisation
   * @param decidedAt the caller's {@code decidedAt}; {@code null} for the clock
   * @param allowance the build's share of the byte budget
   * @param requestId sent with every search and fetch to the OFC, {@code null} for none
   * @return the decision or the refusal
   * @throws InterruptedException if the build is cancelled
   * @throws RuntimeException the policy store's or the allowance's failure
   */
  public BuildOutcome build(
      BuildBody body,
      String organisation,
      @Nullable Instant decidedAt,
      Allowance allowance,
      @Nullable String requestId)
      throws InterruptedException {
    return build(body, organisation, null, decidedAt, allowance, requestId);
  }

  /**
   * Builds and evaluates; an open-trust build keeps its generated policy with the caller's {@code
   * sub} (PROJ-12, AC-11).
   *
   * @param body the build body
   * @param organisation the caller's organisation
   * @param sub the caller's {@code sub}; {@code null} on the command line
   * @param decidedAt the caller's {@code decidedAt}; {@code null} for the clock
   * @param allowance the build's share of the byte budget
   * @param requestId sent with every search and fetch to the OFC, {@code null} for none
   * @return the decision or the refusal
   * @throws InterruptedException if the build is cancelled
   * @throws RuntimeException the policy store's or the allowance's failure
   */
  public BuildOutcome build(
      BuildBody body,
      String organisation,
      @Nullable String sub,
      @Nullable Instant decidedAt,
      Allowance allowance,
      @Nullable String requestId)
      throws InterruptedException {
    // AC-5: before the OFC is asked
    switch (service.decidedAt(body.evaluatedAt(), decidedAt)) {
      case EvaluationService.DecidedAt.At at -> {
        // checked again by the evaluation
      }
      case EvaluationService.DecidedAt.Refused refused -> {
        return refusal(refused.refusal());
      }
    }
    OfcDiscovery ofc = discovery;
    if (ofc == null) {
      return new BuildOutcome.OfcNotConfigured();
    }

    ArtifactRef policyRef;
    TrustPolicy policy = null;
    OpenTrust generator = openTrust;
    if (body.openTrust()) {
      if (generator == null) {
        throw new IllegalStateException("open trust is not set up");
      }
      // PROJ-12: the policy is generated after discovery; until then a placeholder stands in
      policyRef = OPEN_TRUST_PLACEHOLDER;
    } else {
      switch (policies.find(organisation, body.trustPolicy())) {
        case BuildPolicies.Lookup.NotFound n -> {
          return new BuildOutcome.PolicyNotFound();
        }
        case BuildPolicies.Lookup.Retired r -> {
          return new BuildOutcome.PolicyRetired();
        }
        case BuildPolicies.Lookup.Found found -> {
          Validation<TrustPolicy> read = TrustPolicy.read(found.bytes());
          if (!read.isValid()) {
            return new BuildOutcome.Invalid(prefixed("/trustPolicy", read.violations()));
          }
          policyRef = found.ref();
          policy = read.value();
        }
      }
    }

    // AC-19: one deadline for discovery and resolution, from the first question to the OFC
    Instant deadline = clock.instant().plus(resolver.settings().deadline());

    ArtifactRef profileRef = body.profile();
    String purpose = body.purpose();
    if (profileRef == null) {
      switch (ofc.profiles(Objects.requireNonNull(purpose), allowance, requestId, deadline)) {
        case OfcDiscovery.Search.Unavailable<List<OfcDiscovery.ListedProfile>> u -> {
          return new BuildOutcome.OfcUnavailable(u.cause());
        }
        case OfcDiscovery.Search.Found<List<OfcDiscovery.ListedProfile>> found -> {
          List<OfcDiscovery.ListedProfile> listed = found.value();
          if (listed.isEmpty()) {
            return new BuildOutcome.ProfileNotFound(List.of());
          }
          if (listed.size() > 1) {
            return new BuildOutcome.ProfileAmbiguous(listed);
          }
          profileRef = new ArtifactRef(listed.getFirst().id(), listed.getFirst().digest());
        }
      }
    }

    FitnessProfile profile;
    switch (resolver.resolveProfile(profileRef, allowance, requestId, deadline)) {
      case Resolver.Single.DeadlinePassed d -> {
        return new BuildOutcome.OfcUnavailable("deadline");
      }
      case Resolver.Single.Missing missing -> {
        if (ofcUnavailable(missing.asked())) {
          return new BuildOutcome.OfcUnavailable("profile");
        }
        return new BuildOutcome.ProfileNotFound(missing.asked());
      }
      case Resolver.Single.Resolved resolved -> {
        // the evaluation takes the bytes again from the cache or a source
        allowance.give(resolved.bytes().length);
        Validation<FitnessProfile> read = FitnessProfile.read(resolved.bytes());
        if (!read.isValid()) {
          return new BuildOutcome.Invalid(prefixed("/profile", read.violations()));
        }
        profile = read.value();
      }
    }

    // AC-12: the request without reports, before the OFC is searched for them
    List<BuildViolation> early =
        requestViolations(request(body, profile, profileRef, policy, policyRef, List.of()));
    if (!early.isEmpty()) {
      return new BuildOutcome.Invalid(early);
    }

    OfcDiscovery.Reports reports;
    switch (ofc.reports(
        body.assetId(), body.evaluatedAt(), body.openTrust(), allowance, requestId, deadline)) {
      case OfcDiscovery.Search.Unavailable<OfcDiscovery.Reports> u -> {
        return new BuildOutcome.OfcUnavailable(u.cause());
      }
      case OfcDiscovery.Search.Found<OfcDiscovery.Reports> found -> reports = found.value();
    }

    String line = discoveryLine(body.assetId(), reports.searchedAt(), reports.stopped());
    OpenTrustRecord openTrustRecord = null;
    if (generator != null && body.openTrust()) {
      long start = System.nanoTime();
      OpenTrust.Generation generation =
          generator.generate(
              reports.issuers(), definitions(profile), Duration.between(clock.instant(), deadline));
      OpenTrust.Generation.Policy generatedPolicy;
      switch (generation) {
        case OpenTrust.Generation.NoIssuer none -> {
          openTrustEvent(none, REFUSED, start);
          return new BuildOutcome.OpenTrustNoIssuer(none.issuers());
        }
        case OpenTrust.Generation.Policy p -> generatedPolicy = p;
      }
      switch (generated.keep(organisation, sub, generatedPolicy)) {
        case OpenTrustPolicies.Kept.Retired retired -> {
          openTrustEvent(generatedPolicy, REFUSED, start);
          return new BuildOutcome.OpenTrustRetired(retired.digest());
        }
        case OpenTrustPolicies.Kept.Pinned pinned -> {
          openTrustEvent(generatedPolicy, pinned.use().apiName(), start);
          policyRef = pinned.ref();
          openTrustRecord =
              new OpenTrustRecord(pinned.use(), generatedPolicy.issuers(), generatedPolicy.notes());
        }
      }
      line += OPEN_TRUST_SENTENCE;
    }

    JsonObject request = request(body, profile, profileRef, policy, policyRef, reports.pinned());
    List<BuildViolation> late = requestViolations(request);
    if (!late.isEmpty()) {
      return new BuildOutcome.Invalid(late);
    }
    byte[] bytes = Jcs.write(request).value();
    EvaluationResult result =
        service.evaluate(
            new EvaluationInput(bytes, List.of(), organisation, decidedAt),
            allowance,
            requestId,
            new EvidenceSet(line, deadline));
    if (!(result instanceof EvaluationResult.Decided decided)) {
      return refusal(result);
    }
    return new BuildOutcome.Decided(
        decided,
        new DiscoveryRecord(
            purpose,
            body.assetId(),
            reports.searchedAt(),
            reports.pages(),
            reports.listed(),
            reports.pinned().size(),
            reports.notYetValid(),
            reports.withdrawnPinned(),
            reports.stopped()),
        openTrustRecord);
  }

  /** AC-9: the distinct definitions of the profile's requirements. */
  private static List<ArtifactRef> definitions(FitnessProfile profile) {
    List<ArtifactRef> refs = new ArrayList<>();
    for (Requirement requirement : profile.requirements()) {
      refs.add(requirement.statement().definition());
    }
    return refs;
  }

  /** AC-21, AC-22: counts only, no issuer URI, key or kid. */
  private void openTrustEvent(OpenTrust.Generation generation, String policy, long start) {
    int trusted = 0;
    int keys = 0;
    for (OpenTrust.IssuerOutcome issuer : generation.issuers()) {
      if (issuer.trusted()) {
        trusted++;
        keys += Objects.requireNonNull(issuer.keys());
      }
    }
    int leftOut = generation.issuers().size() - trusted;
    LOG.atInfo()
        .setMessage("open-trust.generated")
        .addKeyValue("issuers", generation.issuers().size())
        .addKeyValue("trusted", trusted)
        .addKeyValue("leftOut", leftOut)
        .addKeyValue("keys", keys)
        .addKeyValue("policy", policy)
        .addKeyValue("durationMs", (System.nanoTime() - start) / 1_000_000)
        .log();
    metrics.openTrust(policy, trusted, leftOut);
  }

  private static BuildOutcome refusal(EvaluationResult result) {
    return result instanceof EvaluationResult.EvaluatedAtInFuture
        ? new BuildOutcome.EvaluatedAtInFuture()
        : new BuildOutcome.DecidedAtBeforeEvaluatedAt();
  }

  /** AC-10: the OFC could not be asked (not a not-found, deleted or other answer). */
  private static boolean ofcUnavailable(List<AskedSource> asked) {
    for (AskedSource source : asked) {
      if (source.source().equals(Resolver.OFC) && source.answer() instanceof Answer.Unavailable) {
        return true;
      }
    }
    return false;
  }

  /**
   * The request (AC-20): {@code purpose} is the profile's {@code purpose.id}; {@code
   * requiredExtensions} the profile's declarations followed by the policy's further ones
   * (off-core's {@code RequestAssembler} rule), absent when both are empty. Without a policy (open
   * trust) only the profile's.
   */
  static JsonObject request(
      BuildBody body,
      FitnessProfile profile,
      ArtifactRef profileRef,
      @Nullable TrustPolicy policy,
      ArtifactRef policyRef,
      List<ArtifactRef> reports) {
    Map<String, JsonValue> members = new LinkedHashMap<>();
    members.put("specVersion", new JsonString(OffCore.SPEC_VERSION));
    members.put("type", new JsonString("EvaluationRequest"));
    members.put("id", new JsonString(body.id()));
    members.put("subject", body.subject());
    members.put("scope", body.scope());
    members.put("purpose", new JsonString(profile.purpose().id()));
    members.put("profile", profileRef.toJson());
    members.put("trustPolicy", policyRef.toJson());
    members.put("evaluatedAt", new JsonString(Timestamps.format(body.evaluatedAt())));
    List<JsonValue> resources = new ArrayList<>(reports.size());
    for (ArtifactRef report : reports) {
      resources.add(report.toJson());
    }
    members.put("reportResources", new JsonArray(resources));
    Set<String> extensions = new LinkedHashSet<>();
    extensions.addAll(Objects.requireNonNullElse(profile.requiredExtensions(), List.of()));
    if (policy != null) {
      // a generated policy (PROJ-12) has no requiredExtensions
      extensions.addAll(Objects.requireNonNullElse(policy.requiredExtensions(), List.of()));
    }
    if (!extensions.isEmpty()) {
      List<JsonValue> values = new ArrayList<>();
      for (String extension : extensions) {
        values.add(new JsonString(extension));
      }
      members.put("requiredExtensions", new JsonArray(values));
    }
    return new JsonObject(members);
  }

  /**
   * AC-12: off-core's violations of the request, except those of a scope, which is passed on for
   * the evaluation to decide (EC-10).
   */
  static List<BuildViolation> requestViolations(JsonObject request) {
    Validation<EvaluationRequest> read = EvaluationRequest.read(request);
    List<BuildViolation> violations = new ArrayList<>();
    for (Violation v : read.violations()) {
      if (!v.pointer().equals("/scope") && !v.pointer().startsWith("/scope/")) {
        violations.add(new BuildViolation(v.pointer(), v.code().name()));
      }
    }
    return violations;
  }

  private static List<BuildViolation> prefixed(String prefix, List<Violation> violations) {
    List<BuildViolation> out = new ArrayList<>();
    for (Violation v : violations) {
      out.add(new BuildViolation(prefix + v.pointer(), v.code().name()));
    }
    return out;
  }
}
