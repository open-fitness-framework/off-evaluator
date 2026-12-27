package org.openfitnessframework.off.evaluator.evaluate;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.eval.EvaluationLimits;
import org.openfitnessframework.off.core.eval.EvaluationPreparation;
import org.openfitnessframework.off.core.eval.PreparedEvaluation;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.EvaluationStatus;
import org.openfitnessframework.off.core.model.Evaluator;
import org.openfitnessframework.off.core.model.FitnessDecision;
import org.openfitnessframework.off.core.resolve.ArtifactResolver;
import org.openfitnessframework.off.evaluator.definition.DefinitionFolder;
import org.openfitnessframework.off.evaluator.definition.Support;
import org.openfitnessframework.off.evaluator.definition.SupportedSet;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationRecord.PolicyState;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationRecord.ReportEntry;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationRecord.ReportStatus;
import org.openfitnessframework.off.evaluator.evaluate.PreparationCounter.Work;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;
import org.openfitnessframework.off.evaluator.fetch.HostResolver;
import org.openfitnessframework.off.evaluator.resolve.Resolver;
import org.openfitnessframework.off.evaluator.resolve.ResolverSettings;

/** PROJ-17: one preparation pass gives the decision and the report inventory. */
class SinglePassEvaluationTest {

  private static final String REPORTS = "https://validator.example/reports/";
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-11-28T12:00:03Z"), ZoneOffset.UTC);
  private static final Evaluator IDENTITY = new Evaluator("https://ova.test/ova", "1.2.3");
  private static final UUID ID = new UUID(0x4000L, 0x8000000000000000L);

  @TempDir static Path folder;

  private static Appendix appendix;
  private static SupportedSet definitions;

  private static byte[] good;
  private static byte[] goodAgain;
  private static byte[] stranger;
  private static byte[] otherSubject;
  private static byte[] onlyTrace;
  private static byte[] irrelevant;

  @BeforeAll
  static void setUp() throws Exception {
    appendix = new Appendix();
    Files.write(folder.resolve("completeness.json"), appendix.completeness);
    Files.write(folder.resolve("conformity.json"), appendix.conformity);
    definitions = DefinitionFolder.read(folder);

    good = appendix.report(REPORTS + "good");
    // the same payload signed again: other bytes, a duplicate by content
    goodAgain = appendix.report(REPORTS + "good");
    stranger = appendix.report(REPORTS + "s", "987", "1000", "0.987", appendix.stranger);
    otherSubject =
        appendix.report(
            REPORTS + "subject", t -> t.replace("buildings/geopackage", "buildings/other"));
    // its only record for a requirement has a value that contradicts its details
    onlyTrace =
        appendix.report(
            REPORTS + "trace",
            t ->
                t.replace("off/schema-conformity/1.0", "off/something-else/1.0")
                    .replace("\"value\": \"0.987\"", "\"value\": \"0.5\""));
    irrelevant =
        appendix.report(
            REPORTS + "irrelevant",
            t ->
                t.replace("off/schema-conformity/1.0", "off/something-else/1.0")
                    .replace("off/attribute-completeness/1.0", "off/another-thing/1.0"));
  }

  private static ArtifactRef ref(String name, byte[] bytes) {
    return Appendix.ref(REPORTS + name + ".jwt", bytes);
  }

  private static EvaluationResult.Decided evaluate(
      byte[] request, Set<ArtifactRef> authorized, byte[]... files) {
    Map<ArtifactRef, byte[]> bytes = new HashMap<>();
    for (ArtifactRef policy : authorized) {
      bytes.put(policy, appendix.policy);
    }
    PolicyFiles policies = new PolicyFiles(authorized, bytes);
    Resolver resolver =
        new Resolver(
            ResolverSettings.offline(),
            FetchRules.of(List.of(), List.of()),
            HostResolver.SYSTEM,
            policies,
            CLOCK);
    EvaluationService service =
        new EvaluationService(resolver, policies, definitions, IDENTITY, CLOCK, () -> ID);
    return (EvaluationResult.Decided)
        service.evaluate(new EvaluationInput(request, List.of(files), "org-a", null));
  }

  private static byte[] mixedRequest() {
    ArtifactRef goodRef = ref("good", good);
    return appendix.request(
        appendix.policyRef(),
        List.of(
            goodRef,
            ref("stranger", stranger),
            goodRef,
            ref("good-again", goodAgain),
            ref("subject", otherSubject),
            ref("trace", onlyTrace),
            ref("irrelevant", irrelevant),
            ref("missing", new byte[] {1})));
  }

  private static EvaluationResult.Decided mixed() {
    return evaluate(
        mixedRequest(),
        Set.of(appendix.policyRef()),
        appendix.profile,
        good,
        goodAgain,
        stranger,
        otherSubject,
        onlyTrace,
        irrelevant);
  }

  // AC-1, EC-1: resolve, verify and parse once per distinct report, also when it is pinned twice
  @Test
  void ac1EachDistinctReportIsPreparedOnce() {
    try (PreparationCounter counter = new PreparationCounter()) {
      EvaluationResult.Decided result = mixed();

      assertThat(result.decision().evaluationStatus()).isEqualTo(EvaluationStatus.COMPLETED);
      assertThat(result.record().reports()).hasSize(8);
      Work once = new Work(1, 1, 1);
      // two reports with one payload: verified once each, the payload parsed once for each
      assertThat(counter.work(good)).isEqualTo(new Work(1, 1, 2));
      assertThat(counter.work(goodAgain)).isEqualTo(new Work(1, 1, 2));
      assertThat(counter.work(otherSubject)).isEqualTo(once);
      assertThat(counter.work(onlyTrace)).isEqualTo(once);
      assertThat(counter.work(irrelevant)).isEqualTo(once);
      // no key for its issuer: off-core stops before the signature
      assertThat(counter.work(stranger)).isEqualTo(new Work(1, 0, 0));
    }
  }

  // AC-1: the counter sees a second pass, so the test above cannot pass by accident
  @Test
  void ac1TheCounterNoticesASecondPass() {
    try (PreparationCounter counter = new PreparationCounter()) {
      mixed();
      prepareSeparately();

      assertThat(counter.work(onlyTrace)).isEqualTo(new Work(2, 2, 2));
      assertThat(counter.work(stranger)).isEqualTo(new Work(2, 0, 0));
    }
  }

  // AC-2, EC-1, EC-2: every report status, reason and duplicate target
  @Test
  void ac2TheRecordKeepsEveryReportStatus() {
    EvaluationRecord record = mixed().record();

    // the two signatures of the same payload: the primary has the lower digest
    ArtifactRef goodRef = ref("good", good);
    ArtifactRef againRef = ref("good-again", goodAgain);
    boolean goodFirst = goodRef.digest().value().compareTo(againRef.digest().value()) < 0;
    ArtifactRef primary = goodFirst ? goodRef : againRef;
    ReportEntry accepted = new ReportEntry(primary, ReportStatus.ACCEPTED, List.of(), null);
    ReportEntry goodDuplicate =
        new ReportEntry(goodRef, ReportStatus.DUPLICATE, List.of(), primary);
    assertThat(record.reports())
        .containsExactly(
            goodFirst ? accepted : goodDuplicate,
            excluded(ref("stranger", stranger), "UNTRUSTED_ISSUER"),
            goodDuplicate,
            goodFirst
                ? new ReportEntry(againRef, ReportStatus.DUPLICATE, List.of(), primary)
                : accepted,
            excluded(ref("subject", otherSubject), "SUBJECT_MISMATCH"),
            excluded(ref("trace", onlyTrace), "INVALID_VALUE"),
            new ReportEntry(
                ref("irrelevant", irrelevant), ReportStatus.IRRELEVANT, List.of(), null),
            excluded(ref("missing", new byte[] {1}), "REPORT_UNAVAILABLE"));
    assertThat(record.definitions())
        .extracting(EvaluationRecord.DefinitionUse::support)
        .containsExactly(Support.PLUGIN, Support.GENERIC_ONLY);
    assertThat(Objects.requireNonNull(record.trustPolicy()).state())
        .isEqualTo(PolicyState.AUTHORIZED);
    assertThat(Objects.requireNonNull(record.resolution()).entries()).hasSize(10);
  }

  // AC-2: the same decision and report entries as the former decision call plus preparation
  @Test
  void ac2MatchesTheFormerTwoPasses() {
    EvaluationResult.Decided result = mixed();

    FitnessDecision former =
        org.openfitnessframework.off.core.eval.Evaluator.create(
                resolver(),
                Set.of(appendix.policyRef()),
                definitions.definitions(),
                EvaluationLimits.DEFAULTS,
                IDENTITY)
            .evaluate(
                result.decision().request(), result.decision().id(), result.decision().decidedAt());
    assertThat(jcs(result.decision())).isEqualTo(jcs(former));
    assertThat(result.requestJson()).isEqualTo(mixedRequest());
    assertThat(result.record().reports())
        .isEqualTo(EvaluationService.reports(prepareSeparately().inventory(), former));
  }

  // AC-3, EC-3: a policy outside the organisation ends early, nothing about the reports is claimed
  @Test
  void ac3APolicyOutsideTheOrganisationChecksNoReport() {
    try (PreparationCounter counter = new PreparationCounter()) {
      EvaluationResult.Decided result =
          evaluate(mixedRequest(), Set.of(), appendix.profile, good, stranger);

      assertThat(result.decision().evaluationStatus()).isEqualTo(EvaluationStatus.ERROR);
      assertThat(result.decision().errors())
          .extracting(e -> e.code())
          .containsExactly("POLICY_UNAVAILABLE");
      assertThat(result.record().reports())
          .hasSize(8)
          .allSatisfy(e -> assertThat(e.status()).isEqualTo(ReportStatus.NOT_CHECKED));
      assertThat(result.record().definitions()).hasSize(2);
      assertThat(result.record().resolution()).isNotNull();
      assertThat(counter.work(good)).isEqualTo(new Work(0, 0, 0));
    }
  }

  private static byte[] jcs(FitnessDecision decision) {
    return Jcs.write(decision.toJson()).value();
  }

  private static ReportEntry excluded(ArtifactRef ref, String reason) {
    return new ReportEntry(ref, ReportStatus.EXCLUDED, List.of(reason), null);
  }

  private static PreparedEvaluation prepareSeparately() {
    return (PreparedEvaluation)
        EvaluationPreparation.prepare(
            mixedRequest(),
            resolver(),
            Set.of(appendix.policyRef()),
            definitions.definitions(),
            EvaluationLimits.DEFAULTS);
  }

  /** Every artifact by its digest, the request included. */
  private static ArtifactResolver resolver() {
    Map<Object, byte[]> bytes = new HashMap<>();
    for (byte[] b :
        List.of(
            mixedRequest(),
            appendix.profile,
            appendix.policy,
            good,
            goodAgain,
            stranger,
            otherSubject,
            onlyTrace,
            irrelevant)) {
      bytes.put(Appendix.sha(b), b);
    }
    return ref -> {
      byte[] found = bytes.get(ref.digest());
      return found == null
          ? ArtifactResolver.Lookup.missing("not here")
          : ArtifactResolver.Lookup.found(new ByteArrayInputStream(found));
    };
  }
}
