package org.openfitnessframework.off.evaluator.evaluate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.DecisionError;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.core.model.Evaluator;
import org.openfitnessframework.off.core.model.FitnessDecision;
import org.openfitnessframework.off.evaluator.definition.Support;
import org.openfitnessframework.off.evaluator.definition.SupportedSet;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationRecord.PolicyState;
import org.openfitnessframework.off.evaluator.fetch.HostResolver;
import org.openfitnessframework.off.evaluator.resolve.Outcome;
import org.openfitnessframework.off.evaluator.resolve.ResolutionRecord;

class OfflineEvaluationTest {

  private static final Evaluator IDENTITY = new Evaluator("https://ova.test/ova", "1.2.3");
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-11-28T12:00:03.700Z"), ZoneOffset.UTC);
  private static final long TOTAL = 64L * 1024 * 1024;

  private static Appendix appendix;
  private static SupportedSet definitions;

  @BeforeAll
  static void setUp() {
    appendix = new Appendix();
    definitions =
        SupportedSet.of(
                List.of(
                    Appendix.ref(
                        "https://defs.example.org/off/attribute-completeness/1.0",
                        appendix.completeness),
                    Appendix.ref(
                        "https://defs.example.org/off/schema-conformity/1.0", appendix.conformity)),
                List.of(appendix.completeness, appendix.conformity))
            .value();
  }

  private static PolicyFiles policies(byte[]... files) {
    Map<ArtifactRef, byte[]> map = new java.util.LinkedHashMap<>();
    for (byte[] file : files) {
      map.put(((PolicyFiles.Checked.Valid) PolicyFiles.check(file)).ref(), file);
    }
    return new PolicyFiles(map.keySet(), map);
  }

  private static EvaluationResult.Decided evaluate(
      PolicyFiles policies, DecisionIds ids, EvaluationInput input) {
    EvaluationResult result =
        OfflineEvaluation.service(policies, definitions, IDENTITY, TOTAL, CLOCK, ids)
            .evaluate(input);
    assertThat(result).isInstanceOf(EvaluationResult.Decided.class);
    return (EvaluationResult.Decided) result;
  }

  @Test
  void fitFromFilesOnlyWithSuppliedAndPolicyFileSources() {
    byte[] report = appendix.report("https://validator.example/reports/r1");
    ArtifactRef reportRef = Appendix.ref("https://validator.example/reports/r1.jwt", report);
    byte[] request = appendix.request(appendix.policyRef(), List.of(reportRef));

    EvaluationResult.Decided decided =
        evaluate(
            policies(appendix.policy),
            DecisionIds.random(UUID::randomUUID),
            OfflineEvaluation.input(request, List.of(appendix.profile, report), null));

    FitnessDecision decision = decided.decision();
    assertThat(decision.result()).hasToString("FIT");
    assertThat(decision.id()).startsWith("urn:uuid:");
    assertThat(decision.decidedAt()).isEqualTo(Instant.parse("2026-11-28T12:00:03Z"));
    assertThat(Objects.requireNonNull(decided.record().trustPolicy()).state())
        .isEqualTo(PolicyState.AUTHORIZED);
    assertThat(decided.record().definitions())
        .extracting(EvaluationRecord.DefinitionUse::support)
        .containsExactly(Support.PLUGIN, Support.GENERIC_ONLY);
    ResolutionRecord resolution = Objects.requireNonNull(decided.record().resolution());
    assertThat(resolution.entries())
        .extracting(e -> ((Outcome.Resolved) e.outcome()).source())
        .containsExactly("supplied", "policy-store", "supplied");
  }

  /** PROJ-14, AC-3: a policy pinned by another id is authorized by the digest of a file. */
  @Test
  void aPolicyPinnedByALocationIsAuthorizedByTheDigestOfAFile() {
    byte[] report = appendix.report("https://validator.example/reports/r1");
    ArtifactRef reportRef = Appendix.ref("https://validator.example/reports/r1.jwt", report);
    ArtifactRef byLocation =
        new ArtifactRef(appendix.policyRef().id() + "/3.json", appendix.policyRef().digest());
    byte[] byId = appendix.request(appendix.policyRef(), List.of(reportRef));
    byte[] byLoc = appendix.request(byLocation, List.of(reportRef));
    Instant at = Instant.parse("2026-11-28T12:00:03Z");

    EvaluationResult.Decided documentId =
        evaluate(
            byDigest(appendix.policy),
            fixedIds(),
            OfflineEvaluation.input(byId, List.of(appendix.profile, report), at));
    EvaluationResult.Decided location =
        evaluate(
            byDigest(appendix.policy),
            fixedIds(),
            OfflineEvaluation.input(byLoc, List.of(appendix.profile, report), at));

    assertThat(location.decision().result()).hasToString("FIT");
    assertThat(location.decision().requirementResults())
        .isEqualTo(documentId.decision().requirementResults());
    assertThat(location.decision().limitations()).isEqualTo(documentId.decision().limitations());
    EvaluationRecord.PolicyEntry policy = Objects.requireNonNull(location.record().trustPolicy());
    assertThat(policy.ref()).isEqualTo(byLocation);
    assertThat(policy.state()).isEqualTo(PolicyState.AUTHORIZED);
    assertThat(Objects.requireNonNull(location.record().resolution()).entries())
        .extracting(e -> ((Outcome.Resolved) e.outcome()).source())
        .containsExactly("supplied", "policy-store", "supplied");

    // the exact files of the conformance adapter keep off-core's rule
    EvaluationResult.Decided exact =
        evaluate(
            policies(appendix.policy),
            fixedIds(),
            OfflineEvaluation.input(byLoc, List.of(appendix.profile, report), at));
    assertThat(exact.decision().errors())
        .extracting(DecisionError::code)
        .contains("POLICY_UNAVAILABLE");
    assertThat(Objects.requireNonNull(exact.record().trustPolicy()).state())
        .isEqualTo(PolicyState.NOT_IN_STORE);

    // a digest that is none of the files stays unavailable
    ArtifactRef unknown =
        new ArtifactRef(byLocation.id(), Digests.sha256(appendix.policyVersion("9")));
    EvaluationResult.Decided missing =
        evaluate(
            byDigest(appendix.policy),
            fixedIds(),
            OfflineEvaluation.input(
                appendix.request(unknown, List.of(reportRef)),
                List.of(appendix.profile, report),
                at));
    assertThat(missing.decision().errors())
        .extracting(DecisionError::code)
        .contains("POLICY_UNAVAILABLE");
    assertThat(Objects.requireNonNull(missing.record().trustPolicy()).state())
        .isEqualTo(PolicyState.NOT_IN_STORE);
  }

  private static PolicyFiles byDigest(byte[] file) {
    return PolicyFiles.byDigest(
        Map.of(((PolicyFiles.Checked.Valid) PolicyFiles.check(file)).ref(), file));
  }

  private static DecisionIds fixedIds() {
    return DecisionIds.random(() -> new UUID(0, 1));
  }

  @Test
  void aPolicyThatIsNotAmongTheFilesGivesPolicyUnavailable() {
    byte[] other = appendix.policyVersion("4");
    byte[] request = appendix.request(appendix.policyRef(), List.of());

    EvaluationResult.Decided decided =
        evaluate(
            policies(other),
            DecisionIds.random(UUID::randomUUID),
            OfflineEvaluation.input(request, List.of(appendix.profile, appendix.policy), null));

    assertThat(decided.decision().result()).isNull();
    assertThat(decided.decision().errors())
        .extracting(DecisionError::code)
        .contains("POLICY_UNAVAILABLE");
    assertThat(Objects.requireNonNull(decided.record().trustPolicy()).state())
        .isEqualTo(PolicyState.NOT_IN_STORE);
  }

  @Test
  void noAuthorizedPolicyGivesPolicyUnavailable() {
    byte[] request = appendix.request(appendix.policyRef(), List.of());

    EvaluationResult.Decided decided =
        evaluate(
            new PolicyFiles(Set.of(), Map.of()),
            DecisionIds.random(UUID::randomUUID),
            OfflineEvaluation.input(request, List.of(appendix.profile), null));

    assertThat(decided.decision().errors())
        .extracting(DecisionError::code)
        .contains("POLICY_UNAVAILABLE");
  }

  @Test
  void anAuthorizedPolicyWithoutBytesIsMissing() {
    byte[] request = appendix.request(appendix.policyRef(), List.of());

    EvaluationResult.Decided decided =
        evaluate(
            new PolicyFiles(Set.of(appendix.policyRef()), Map.of()),
            DecisionIds.random(UUID::randomUUID),
            OfflineEvaluation.input(request, List.of(appendix.profile, appendix.policy), null));

    assertThat(decided.decision().errors())
        .extracting(DecisionError::code)
        .contains("POLICY_UNAVAILABLE");
    assertThat(Objects.requireNonNull(decided.record().trustPolicy()).state())
        .isEqualTo(PolicyState.AUTHORIZED);
  }

  @Test
  void requestPinnedUnderAGivenIdWithADigestDerivedDecisionId() {
    byte[] request = appendix.request(appendix.policyRef(), List.of());
    Instant decidedAt = Instant.parse(Appendix.EVALUATED_AT);

    EvaluationResult.Decided first =
        evaluate(
            policies(appendix.policy),
            DecisionIds.fromRequestDigest(),
            OfflineEvaluation.input(
                request, List.of(appendix.profile), decidedAt, "https://case.example/request"));
    EvaluationResult.Decided second =
        evaluate(
            policies(appendix.policy),
            DecisionIds.fromRequestDigest(),
            OfflineEvaluation.input(
                request, List.of(appendix.profile), decidedAt, "https://case.example/request"));

    String hex = Digests.sha256(request).value();
    assertThat(first.decision().id()).isEqualTo("urn:ova:decision:" + hex);
    assertThat(first.decision().request())
        .isEqualTo(new ArtifactRef("https://case.example/request", Digests.sha256(request)));
    assertThat(first.decision().decidedAt()).isEqualTo(decidedAt);
    assertThat(first.decision().result()).hasToString("NOT_ASSESSABLE");
    assertThat(first.decision()).isEqualTo(second.decision());
  }

  @Test
  void decisionIds() {
    Digest digest = new Digest(Digest.SHA_256, "ab".repeat(32));
    assertThat(DecisionIds.fromRequestDigest().next(digest))
        .isEqualTo("urn:ova:decision:" + "ab".repeat(32));
    UUID uuid = UUID.fromString("123E4567-E89B-42D3-A456-426614174000");
    assertThat(DecisionIds.random(() -> uuid).next(digest))
        .isEqualTo("urn:uuid:123e4567-e89b-42d3-a456-426614174000");
  }

  @Test
  void policyFilesCheckAndAnswer() {
    PolicyFiles.Checked valid = PolicyFiles.check(appendix.policy);
    assertThat(valid).isEqualTo(new PolicyFiles.Checked.Valid(appendix.policyRef()));
    assertThat(PolicyFiles.check(new byte[PolicyFiles.MAX_POLICY_BYTES + 1]))
        .isInstanceOf(PolicyFiles.Checked.TooLarge.class);
    assertThat(PolicyFiles.check("{}".getBytes(StandardCharsets.UTF_8)))
        .isInstanceOfSatisfying(
            PolicyFiles.Checked.Invalid.class, i -> assertThat(i.codes()).isNotEmpty());
    assertThat(PolicyFiles.check("not json".getBytes(StandardCharsets.UTF_8)))
        .isInstanceOf(PolicyFiles.Checked.Invalid.class);

    PolicyFiles files = policies(appendix.policy);
    ArtifactRef other = Appendix.ref(Appendix.POLICY_ID, new byte[] {1});
    assertThat(files.authorized("any")).containsExactly(appendix.policyRef());
    assertThat(files.state("any", appendix.policyRef())).isEqualTo(PolicyState.AUTHORIZED);
    assertThat(files.state("any", other)).isEqualTo(PolicyState.NOT_IN_STORE);
    assertThat(files.find(null, appendix.policyRef())).hasValue(appendix.policy);
    assertThat(files.find("any", other)).isEmpty();
    assertThatThrownBy(() -> new PolicyFiles(Set.of(), Map.of(other, new byte[] {1})))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void supportedSetFromGivenDefinitions() {
    assertThat(definitions.size()).isEqualTo(2);
    assertThat(definitions.pluginCount()).isEqualTo(1);
    assertThat(SupportedSet.of(List.of(), List.of()).value().size()).isZero();
    assertThat(
            SupportedSet.of(
                    List.of(Appendix.ref("https://defs.example/x", new byte[] {1})),
                    List.of(new byte[] {1}))
                .isValid())
        .isFalse();
    assertThatThrownBy(() -> SupportedSet.of(List.of(), List.of(new byte[0])))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void theOfflineHostResolverResolvesNothing() {
    assertThatThrownBy(() -> HostResolver.NONE.resolve("example.org"))
        .isInstanceOf(java.net.UnknownHostException.class);
  }
}
