package org.openfitnessframework.off.evaluator.evaluate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.Evaluator;
import org.openfitnessframework.off.core.model.ExcludedTraceEntry;
import org.openfitnessframework.off.core.model.FitnessDecision;
import org.openfitnessframework.off.core.model.RequirementResult;
import org.openfitnessframework.off.evaluator.definition.DefinitionFolder;
import org.openfitnessframework.off.evaluator.definition.Support;
import org.openfitnessframework.off.evaluator.definition.SupportedSet;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationRecord.PolicyState;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationRecord.ReportStatus;
import org.openfitnessframework.off.evaluator.fetch.Allowance;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;
import org.openfitnessframework.off.evaluator.fetch.HostResolver;
import org.openfitnessframework.off.evaluator.policy.StoreUnavailableException;
import org.openfitnessframework.off.evaluator.resolve.Outcome;
import org.openfitnessframework.off.evaluator.resolve.Resolver;
import org.openfitnessframework.off.evaluator.resolve.ResolverSettings;
import org.openfitnessframework.off.evaluator.resolve.TrustPolicySource;

class EvaluationServiceTest {

  private static final String ORG = "org-a";
  private static final Instant NOW = Instant.parse("2026-11-28T12:00:03.700Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  private static final Evaluator IDENTITY = new Evaluator("https://ova.test/ova", "1.2.3");

  @TempDir static Path folder;

  private static Appendix appendix;
  private static SupportedSet definitions;

  /** Stored versions: org → policy bytes → retired. */
  private final Map<String, Map<ArtifactRef, Boolean>> stored = new HashMap<>();

  private final Map<ArtifactRef, byte[]> storedBytes = new HashMap<>();

  @BeforeAll
  static void setUp() throws Exception {
    appendix = new Appendix();
    Files.write(folder.resolve("completeness.json"), appendix.completeness);
    Files.write(folder.resolve("conformity.json"), appendix.conformity);
    definitions = DefinitionFolder.read(folder);
  }

  private void store(String org, byte[] policy, boolean retired) {
    ArtifactRef ref = Appendix.ref(Appendix.POLICY_ID, policy);
    stored.computeIfAbsent(org, o -> new HashMap<>()).put(ref, retired);
    storedBytes.put(ref, policy);
  }

  private final TrustPolicySource source =
      (organisation, ref) -> {
        Map<ArtifactRef, Boolean> versions = stored.getOrDefault(organisation, Map.of());
        for (var e : versions.entrySet()) {
          if (e.getKey().digest().equals(ref.digest()) && !e.getValue()) {
            return Optional.ofNullable(storedBytes.get(e.getKey()));
          }
        }
        return Optional.empty();
      };

  private final PolicyAuthority authority =
      new PolicyAuthority() {
        @Override
        public Set<ArtifactRef> authorized(String organisation) {
          Set<ArtifactRef> refs = new HashSet<>();
          stored
              .getOrDefault(organisation, Map.of())
              .forEach((ref, retired) -> {
                if (!retired) {
                  refs.add(ref);
                }
              });
          return refs;
        }

        @Override
        public PolicyState state(String organisation, ArtifactRef ref) {
          Boolean retired = stored.getOrDefault(organisation, Map.of()).get(ref);
          return retired == null
              ? PolicyState.NOT_IN_STORE
              : retired ? PolicyState.RETIRED : PolicyState.AUTHORIZED;
        }
      };

  private EvaluationService service(PolicyAuthority policies, Clock resolverClock) {
    Resolver resolver =
        new Resolver(
            ResolverSettings.offline(),
            FetchRules.of(List.of(), List.of()),
            HostResolver.SYSTEM,
            source,
            resolverClock);
    return new EvaluationService(
        resolver, policies, definitions, IDENTITY, CLOCK, UUID::randomUUID);
  }

  private EvaluationService service() {
    return service(authority, CLOCK);
  }

  private static EvaluationResult.Decided decided(EvaluationResult result) {
    assertThat(result).isInstanceOf(EvaluationResult.Decided.class);
    return (EvaluationResult.Decided) result;
  }

  private EvaluationResult.Decided evaluate(byte[] request, byte[]... files) {
    return decided(
        service()
            .evaluate(new EvaluationInput(request, List.of(files), ORG, null), Allowance.NONE));
  }

  @Test
  void fitFromSuppliedProfileAndReport() {
    store(ORG, appendix.policy, false);
    byte[] report = appendix.report("https://validator.example/reports/r1");
    ArtifactRef reportRef = Appendix.ref("https://validator.example/reports/r1.jwt", report);
    byte[] request = appendix.request(appendix.policyRef(), List.of(reportRef));

    EvaluationResult.Decided result = evaluate(request, appendix.profile, report);

    FitnessDecision decision = result.decision();
    assertThat(decision.result()).hasToString("FIT");
    assertThat(decision.id()).matches("urn:uuid:[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-.*");
    assertThat(decision.decidedAt()).isEqualTo(Instant.parse("2026-11-28T12:00:03Z"));
    assertThat(decision.evaluator()).isEqualTo(IDENTITY);
    assertThat(decision.request())
        .isEqualTo(
            new ArtifactRef(
                "https://city.example/evaluations/2026-11-28-1", Appendix.sha(request)));
    assertThat(result.requestJson()).isEqualTo(request);
    EvaluationRecord record = result.record();
    assertThat(record.reports())
        .singleElement()
        .satisfies(e -> {
          assertThat(e.ref()).isEqualTo(reportRef);
          assertThat(e.status()).isEqualTo(ReportStatus.ACCEPTED);
        });
    assertThat(policy(record).state()).isEqualTo(PolicyState.AUTHORIZED);
    assertThat(record.definitions())
        .extracting(EvaluationRecord.DefinitionUse::support)
        .containsExactly(Support.PLUGIN, Support.GENERIC_ONLY);
    assertThat(resolution(record).entries())
        .extracting(e -> ((Outcome.Resolved) e.outcome()).source())
        .containsExactly("supplied", "policy-store", "supplied");
    assertThat(resolution(record).unusedFiles()).isEmpty();
    assertThat(result.resolvedBytes())
        .isEqualTo(appendix.profile.length + appendix.policy.length + report.length);
  }

  @Test
  void pluginFindsAnInvalidValueAndInconclusive() {
    store(ORG, appendix.policy, false);
    byte[] wrong =
        appendix.report(
            "https://validator.example/reports/w", "987", "1000", "0.98", appendix.signer);
    byte[] zero =
        appendix.report("https://validator.example/reports/z", "0", "0", "0", appendix.signer);
    ArtifactRef wrongRef = Appendix.ref("https://validator.example/reports/w.jwt", wrong);
    ArtifactRef zeroRef = Appendix.ref("https://validator.example/reports/z.jwt", zero);

    EvaluationResult.Decided result =
        evaluate(
            appendix.request(appendix.policyRef(), List.of(wrongRef, zeroRef)),
            appendix.profile,
            wrong,
            zero);

    RequirementResult height = result.decision().requirementResults().get(1);
    assertThat(height.outcome()).hasToString("UNKNOWN");
    assertThat(height.excludedTrace())
        .extracting(ExcludedTraceEntry::reasons)
        .containsExactlyInAnyOrder(List.of("INVALID_VALUE"), List.of("INCONCLUSIVE"));
  }

  @Test
  void untrustedMissingAndDuplicateReports() {
    store(ORG, appendix.policy, false);
    byte[] stranger =
        appendix.report(
            "https://validator.example/reports/s", "987", "1000", "0.987", appendix.stranger);
    ArtifactRef strangerRef = Appendix.ref("https://validator.example/reports/s.jwt", stranger);
    ArtifactRef missing = Appendix.ref("https://validator.example/reports/m.jwt", new byte[] {1});
    byte[] good = appendix.report("https://validator.example/reports/g");
    ArtifactRef goodRef = Appendix.ref("https://validator.example/reports/g.jwt", good);

    EvaluationResult.Decided result =
        evaluate(
            appendix.request(appendix.policyRef(), List.of(strangerRef, missing, goodRef, goodRef)),
            appendix.profile,
            stranger,
            good);

    List<EvaluationRecord.ReportEntry> reports = result.record().reports();
    assertThat(reports.get(0).status()).isEqualTo(ReportStatus.EXCLUDED);
    assertThat(reports.get(0).reasons()).containsExactly("UNTRUSTED_ISSUER");
    assertThat(reports.get(1).reasons()).containsExactly("REPORT_UNAVAILABLE");
    assertThat(reports.get(2).status()).isEqualTo(ReportStatus.ACCEPTED);
    assertThat(reports.get(3).status()).isEqualTo(ReportStatus.DUPLICATE);
    assertThat(reports.get(3).duplicateOf()).isEqualTo(goodRef);
  }

  @Test
  void excludedOnlyByTraceAndIrrelevantReports() {
    store(ORG, appendix.policy, false);
    byte[] wrong =
        appendix.report(
            "https://validator.example/reports/w", "987", "1000", "0.98", appendix.signer);
    byte[] good = appendix.report("https://validator.example/reports/g");
    FitnessDecision decision =
        evaluate(
                appendix.request(
                    appendix.policyRef(),
                    List.of(
                        Appendix.ref("https://validator.example/reports/w.jwt", wrong),
                        Appendix.ref("https://validator.example/reports/g.jwt", good))),
                appendix.profile,
                wrong,
                good)
            .decision();
    // a decision without accepted entries for w: only the excluded entry names it
    FitnessDecision onlyExcluded =
        new FitnessDecision(
            decision.id(),
            decision.request(),
            decision.evaluator(),
            decision.decidedAt(),
            decision.evaluationStatus(),
            decision.result(),
            List.of(
                new RequirementResult(
                    "height-completeness",
                    org.openfitnessframework.off.core.model.RequirementOutcome.UNKNOWN,
                    List.of("NO_ADMISSIBLE_EVIDENCE"),
                    List.of(),
                    List.of(
                        new ExcludedTraceEntry(
                            "https://validator.example/reports/w",
                            "heightCompleteness",
                            List.of("INVALID_VALUE"))))),
            List.of(),
            decision.limitations());
    var service = service();
    var prepared =
        org.openfitnessframework.off.core.eval.EvaluationPreparation.prepare(
            appendix.request(
                appendix.policyRef(),
                List.of(
                    Appendix.ref("https://validator.example/reports/w.jwt", wrong),
                    Appendix.ref("https://validator.example/reports/g.jwt", good))),
            ref -> {
              byte[] bytes =
                  ref.id().endsWith("w.jwt")
                      ? wrong
                      : ref.id().endsWith("g.jwt")
                          ? good
                          : ref.id().startsWith(Appendix.POLICY_ID)
                              ? appendix.policy
                              : appendix.profile;
              return org.openfitnessframework.off.core.resolve.ArtifactResolver.Lookup.found(
                  new java.io.ByteArrayInputStream(bytes));
            },
            List.of(appendix.policyRef()),
            service.definitions().definitions(),
            org.openfitnessframework.off.core.eval.EvaluationLimits.DEFAULTS);
    var inventory =
        ((org.openfitnessframework.off.core.eval.PreparedEvaluation) prepared).inventory();

    List<EvaluationRecord.ReportEntry> reports = EvaluationService.reports(inventory, onlyExcluded);

    assertThat(reports.get(0).status()).isEqualTo(ReportStatus.EXCLUDED);
    assertThat(reports.get(0).reasons()).containsExactly("INVALID_VALUE");
    assertThat(reports.get(1).status()).isEqualTo(ReportStatus.IRRELEVANT);
  }

  @Test
  void retiredPolicyGivesPolicyUnavailable() {
    store(ORG, appendix.policy, true);
    store(ORG, appendix.policyVersion("4"), false);
    byte[] report = appendix.report("https://validator.example/reports/r1");
    ArtifactRef reportRef = Appendix.ref("https://validator.example/reports/r1.jwt", report);

    EvaluationResult.Decided result =
        evaluate(
            appendix.request(appendix.policyRef(), List.of(reportRef)), appendix.profile, report);

    assertThat(result.decision().evaluationStatus()).hasToString("ERROR");
    assertThat(result.decision().errors()).extracting(e -> e.code()).contains("POLICY_UNAVAILABLE");
    assertThat(result.record().reports())
        .extracting(EvaluationRecord.ReportEntry::status)
        .containsExactly(ReportStatus.NOT_CHECKED);
    assertThat(policy(result.record()).state()).isEqualTo(PolicyState.RETIRED);
    assertThat(result.record().definitions()).hasSize(2);
    assertThat(resolution(result.record()).entries().get(1).outcome())
        .isInstanceOf(Outcome.Missing.class);
  }

  @Test
  void organisationWithoutVersions() {
    EvaluationResult.Decided result =
        evaluate(appendix.request(appendix.policyRef(), List.of()), appendix.profile);

    assertThat(result.decision().errors()).extracting(e -> e.code()).contains("POLICY_UNAVAILABLE");
    assertThat(policy(result.record()).state()).isEqualTo(PolicyState.NOT_IN_STORE);
  }

  @Test
  void invalidRequestResolvesNothing() {
    PolicyAuthority refusing =
        new PolicyAuthority() {
          @Override
          public Set<ArtifactRef> authorized(String organisation) {
            throw new AssertionError("not asked");
          }

          @Override
          public PolicyState state(String organisation, ArtifactRef ref) {
            throw new AssertionError("not asked");
          }
        };
    byte[] file = "a file".getBytes(StandardCharsets.UTF_8);
    byte[] request = "not json".getBytes(StandardCharsets.UTF_8);

    EvaluationResult.Decided result =
        decided(
            service(refusing, CLOCK)
                .evaluate(
                    new EvaluationInput(request, List.of(file, request), ORG, null),
                    Allowance.NONE));

    assertThat(result.decision().errors())
        .extracting(e -> e.code())
        .containsExactly("INVALID_REQUEST");
    assertThat(result.decision().request().id()).isEqualTo(EvaluationService.UNREADABLE_REQUEST);
    assertThat(result.requestJson()).isNull();
    assertThat(result.record().reports()).isEmpty();
    assertThat(result.record().trustPolicy()).isNull();
    assertThat(result.record().definitions()).isEmpty();
    assertThat(resolution(result.record()).entries()).isEmpty();
    assertThat(resolution(result.record()).unusedFiles()).hasSize(2);
  }

  @Test
  void jsonThatIsNotAnObjectAndRequestsWithExtensions() {
    EvaluationResult.Decided array = evaluate("[1]".getBytes(StandardCharsets.UTF_8));
    assertThat(array.requestJson()).isNotNull();
    assertThat(array.decision().request().id()).isEqualTo(EvaluationService.UNREADABLE_REQUEST);

    String text =
        new String(appendix.request(appendix.policyRef(), List.of()), StandardCharsets.UTF_8)
            .replace(
                "\"reportResources\":[]",
                "\"reportResources\":[],\"requiredExtensions\":[\"https://ext.example/x\"]");
    EvaluationResult.Decided extension = evaluate(text.getBytes(StandardCharsets.UTF_8));
    assertThat(extension.decision().errors())
        .extracting(e -> e.code())
        .contains("UNSUPPORTED_EXTENSION");
    assertThat(extension.record().trustPolicy()).isNull();
    assertThat(extension.decision().request().id())
        .isEqualTo("https://city.example/evaluations/2026-11-28-1");
  }

  @Test
  void requestOverTheDocumentLimit() {
    byte[] request = new byte[16 * 1024 * 1024 + 1];
    Arrays.fill(request, (byte) ' ');

    EvaluationResult.Decided result = evaluate(request);

    assertThat(result.decision().errors())
        .extracting(e -> e.code())
        .containsExactly("RESOURCE_LIMIT");
    assertThat(result.requestJson()).isNull();
  }

  @Test
  void decidedAtRules() {
    byte[] future = withEvaluatedAt("2026-11-28T12:01:04Z");
    assertThat(
            service().evaluate(new EvaluationInput(future, List.of(), ORG, null), Allowance.NONE))
        .isInstanceOf(EvaluationResult.EvaluatedAtInFuture.class);

    byte[] skew = withEvaluatedAt("2026-11-28T12:01:03Z");
    assertThat(evaluate(skew).decision().decidedAt())
        .isEqualTo(Instant.parse("2026-11-28T12:01:03Z"));

    Instant given = Instant.parse("2030-01-01T00:00:00Z");
    assertThat(
            decided(
                    service()
                        .evaluate(
                            new EvaluationInput(future, List.of(), ORG, given), Allowance.NONE))
                .decision()
                .decidedAt())
        .isEqualTo(given);
    assertThat(
            service()
                .evaluate(
                    new EvaluationInput(
                        future, List.of(), ORG, Instant.parse("2026-11-28T12:00:00Z")),
                    Allowance.NONE))
        .isInstanceOf(EvaluationResult.DecidedAtBeforeEvaluatedAt.class);

    // an otherwise invalid request still has its evaluatedAt read
    byte[] invalid = "{\"evaluatedAt\":\"2026-11-29T00:00:00Z\"}".getBytes(StandardCharsets.UTF_8);
    assertThat(
            service().evaluate(new EvaluationInput(invalid, List.of(), ORG, null), Allowance.NONE))
        .isInstanceOf(EvaluationResult.EvaluatedAtInFuture.class);
    byte[] badTime = "{\"evaluatedAt\":\"tomorrow\"}".getBytes(StandardCharsets.UTF_8);
    assertThat(evaluate(badTime).decision().decidedAt())
        .isEqualTo(Instant.parse("2026-11-28T12:00:03Z"));
  }

  private byte[] withEvaluatedAt(String time) {
    return new String(appendix.request(appendix.policyRef(), List.of()), StandardCharsets.UTF_8)
        .replace(Appendix.EVALUATED_AT, time)
        .getBytes(StandardCharsets.UTF_8);
  }

  // AC-47: the configured total applies to the resolution, before off-core
  @Test
  void overTheConfiguredTotalGivesResourceLimit() {
    store(ORG, appendix.policy, false);
    byte[] report = appendix.report("https://validator.example/reports/r1");
    ArtifactRef reportRef = Appendix.ref("https://validator.example/reports/r1.jwt", report);
    byte[] request = appendix.request(appendix.policyRef(), List.of(reportRef));
    long total = appendix.profile.length + appendix.policy.length + report.length - 1L;
    Resolver resolver =
        new Resolver(
            ResolverSettings.offline(),
            FetchRules.of(List.of(), List.of()),
            HostResolver.SYSTEM,
            source,
            CLOCK,
            total);
    EvaluationService service =
        new EvaluationService(resolver, authority, definitions, IDENTITY, CLOCK, UUID::randomUUID);

    EvaluationResult.Decided result =
        decided(
            service.evaluate(
                new EvaluationInput(request, List.of(appendix.profile, report), ORG, null),
                Allowance.NONE));

    assertThat(result.decision().errors())
        .singleElement()
        .satisfies(e -> {
          assertThat(e.code()).isEqualTo("RESOURCE_LIMIT");
          assertThat(e.message()).contains(Long.toString(total));
        });
    assertThat(result.record().resolution()).isNull();
  }

  @Test
  void resolutionDeadlineGivesResourceLimit() {
    store(ORG, appendix.policy, false);
    Clock running =
        new Clock() {
          private final AtomicLong seconds = new AtomicLong();

          @Override
          public ZoneId getZone() {
            return ZoneOffset.UTC;
          }

          @Override
          public Clock withZone(ZoneId zone) {
            return this;
          }

          @Override
          public Instant instant() {
            return NOW.plusSeconds(seconds.getAndAdd(3600));
          }
        };
    ArtifactRef reportRef = Appendix.ref("https://validator.example/reports/r.jwt", new byte[] {2});

    EvaluationResult.Decided result =
        decided(
            service(authority, running)
                .evaluate(
                    new EvaluationInput(
                        appendix.request(appendix.policyRef(), List.of(reportRef)),
                        List.of(appendix.profile),
                        ORG,
                        null),
                    Allowance.NONE));

    FitnessDecision decision = result.decision();
    assertThat(decision.evaluationStatus()).hasToString("ERROR");
    assertThat(decision.result()).isNull();
    assertThat(decision.requirementResults()).isEmpty();
    assertThat(decision.errors()).extracting(e -> e.code()).containsExactly("RESOURCE_LIMIT");
    assertThat(decision.limitations())
        .containsExactly(
            org.openfitnessframework.off.core.eval.Evaluator.SUBMITTED_ONLY,
            org.openfitnessframework.off.core.eval.Evaluator.NO_REVOCATION);
    assertThat(result.record().reports())
        .extracting(EvaluationRecord.ReportEntry::status)
        .containsExactly(ReportStatus.NOT_CHECKED);
    assertThat(policy(result.record()).state()).isEqualTo(PolicyState.AUTHORIZED);
    assertThat(result.record().definitions()).isEmpty();
    assertThat(result.record().resolution()).isNull();
  }

  @Test
  void storeFailureIsPassedOn() {
    PolicyAuthority down =
        new PolicyAuthority() {
          @Override
          public Set<ArtifactRef> authorized(String organisation) {
            throw new StoreUnavailableException(new java.sql.SQLException("down", "08001"));
          }

          @Override
          public PolicyState state(String organisation, ArtifactRef ref) {
            return PolicyState.NOT_IN_STORE;
          }
        };
    byte[] request = appendix.request(appendix.policyRef(), List.of());

    assertThatThrownBy(() ->
            service(down, CLOCK)
                .evaluate(new EvaluationInput(request, List.of(), ORG, null), Allowance.NONE))
        .isInstanceOf(StoreUnavailableException.class);
  }

  @Test
  void deterministicWhateverTheOrderOfFiles() {
    store(ORG, appendix.policy, false);
    byte[] a = appendix.report("https://validator.example/reports/a");
    byte[] b = appendix.report("https://validator.example/reports/b");
    byte[] request =
        appendix.request(
            appendix.policyRef(),
            List.of(
                Appendix.ref("https://validator.example/reports/a.jwt", a),
                Appendix.ref("https://validator.example/reports/b.jwt", b)));

    EvaluationResult.Decided first = evaluate(request, appendix.profile, a, b);
    EvaluationResult.Decided second = evaluate(request, b, a, appendix.profile);

    assertThat(first.decision().id()).isNotEqualTo(second.decision().id());
    assertThat(first.decision().requirementResults())
        .isEqualTo(second.decision().requirementResults());
    assertThat(first.decision().limitations()).isEqualTo(second.decision().limitations());
    assertThat(first.record().reports()).isEqualTo(second.record().reports());
    assertThat(first.record().definitions()).isEqualTo(second.record().definitions());
  }

  @Test
  void unusedFilesAreGivenBackToTheBudget() {
    store(ORG, appendix.policy, false);
    byte[] unused = new byte[1000];
    byte[] request = appendix.request(appendix.policyRef(), List.of());
    List<Long> given = new ArrayList<>();
    List<Long> taken = new ArrayList<>();
    Allowance counting =
        new Allowance() {
          @Override
          public void take(long bytes) {
            taken.add(bytes);
          }

          @Override
          public void give(long bytes) {
            given.add(bytes);
          }
        };

    EvaluationResult.Decided result =
        decided(
            service()
                .evaluate(
                    new EvaluationInput(
                        request, List.of(appendix.profile, unused, request), ORG, null),
                    counting));

    // the request bytes supplied as a file are unused too (EC-5)
    assertThat(resolution(result.record()).unusedFiles()).hasSize(2);
    assertThat(given).containsExactly((long) unused.length + request.length);
    // the store policy is taken when resolved
    assertThat(taken).containsExactly((long) appendix.policy.length);
  }

  private static EvaluationRecord.PolicyEntry policy(EvaluationRecord record) {
    return java.util.Objects.requireNonNull(record.trustPolicy());
  }

  private static org.openfitnessframework.off.evaluator.resolve.ResolutionRecord resolution(
      EvaluationRecord record) {
    return java.util.Objects.requireNonNull(record.resolution());
  }
}
