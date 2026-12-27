package org.openfitnessframework.off.evaluator.build;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.EvaluationRequest;
import org.openfitnessframework.off.core.model.Evaluator;
import org.openfitnessframework.off.core.model.FitnessDecision;
import org.openfitnessframework.off.evaluator.definition.DefinitionFolder;
import org.openfitnessframework.off.evaluator.definition.SupportedSet;
import org.openfitnessframework.off.evaluator.evaluate.Appendix;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationInput;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationRecord;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationResult;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationService;
import org.openfitnessframework.off.evaluator.evaluate.PolicyFiles;
import org.openfitnessframework.off.evaluator.evaluate.PreparationCounter;
import org.openfitnessframework.off.evaluator.fetch.Allowance;
import org.openfitnessframework.off.evaluator.fetch.FetchLocation;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;
import org.openfitnessframework.off.evaluator.fetch.HostResolver;
import org.openfitnessframework.off.evaluator.observe.CoreMetrics;
import org.openfitnessframework.off.evaluator.resolve.Answer;
import org.openfitnessframework.off.evaluator.resolve.Resolver;
import org.openfitnessframework.off.evaluator.resolve.ResolverSettings;

/** PROJ-11: builds against an in-process stub OFC (AC-36), the request, the line and the record. */
class RequestBuilderTest {

  static final String ORG = "org-a";
  static final String ASSET = "https://data.city.example/buildings";
  static final String PURPOSE = "https://purposes.example.org/3d-city-model";
  static final Instant NOW = Instant.parse("2026-11-28T12:00:03.700Z");
  static final FetchRules RULES = FetchRules.of(List.of("ofc.test"), List.of());
  static final HostResolver LOOPBACK = host -> List.of(InetAddress.getLoopbackAddress());

  @TempDir static Path folder;

  static Appendix appendix;
  static SupportedSet definitions;

  StubOfc ofc;
  MutableClock clock;
  final List<String> searches = new ArrayList<>();

  @BeforeAll
  static void setUpDefinitions() throws Exception {
    appendix = new Appendix();
    Files.write(folder.resolve("completeness.json"), appendix.completeness);
    Files.write(folder.resolve("conformity.json"), appendix.conformity);
    definitions = DefinitionFolder.read(folder);
  }

  @BeforeEach
  void start() throws Exception {
    ofc = new StubOfc();
    clock = new MutableClock(NOW);
    ofc.put(appendix.profile);
  }

  @AfterEach
  void stop() {
    ofc.close();
  }

  // --- set-up ----------------------------------------------------------------------------------

  ResolverSettings settings(Duration deadline) {
    return new ResolverSettings(
        FetchLocation.base(ofc.base(), RULES),
        List.of(),
        List.of(),
        Duration.ofSeconds(10),
        ResolverSettings.DEFAULT_PARALLELISM,
        deadline,
        ResolverSettings.DEFAULT_CACHE_BYTES);
  }

  RequestBuilder builder(boolean withOfc, BuildPolicies policies, Duration deadline) {
    PolicyFiles files =
        new PolicyFiles(
            Set.of(appendix.policyRef()), Map.of(appendix.policyRef(), appendix.policy));
    ResolverSettings settings = settings(deadline);
    Resolver resolver = new Resolver(settings, RULES, LOOPBACK, files, clock);
    EvaluationService service =
        new EvaluationService(
            resolver,
            files,
            definitions,
            new Evaluator("https://ova.test/ova", "1.0.0"),
            clock,
            UUID::randomUUID);
    CoreMetrics metrics =
        new CoreMetrics() {
          @Override
          public void discoverySearch(String target, String result) {
            searches.add(target + ":" + result);
          }
        };
    OfcDiscovery discovery =
        withOfc
            ? new OfcDiscovery(
                FetchLocation.base(ofc.base(), RULES),
                RULES,
                LOOPBACK,
                Duration.ofSeconds(10),
                clock,
                metrics)
            : null;
    return new RequestBuilder(service, resolver, policies, discovery, clock);
  }

  RequestBuilder builder() {
    return builder(
        true, BuildPolicies.file(appendix.policyRef(), appendix.policy), Duration.ofMinutes(2));
  }

  static String body(String profileOrPurpose, String extra) {
    return "{\"subject\":{\"assetId\":\""
        + ASSET
        + "\",\"representationId\":\"https://data.city.example/buildings/geopackage\","
        + "\"snapshotId\":\"https://data.city.example/buildings/snapshots/2026-11-01\","
        + "\"digestKind\":\"content\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":"
        + "\"94cb6a728b545adccb461ebb4f34088002a6dd57160f4e8203c07e1f11ad0df6\"}},"
        + profileOrPurpose
        + ",\"evaluatedAt\":\"2026-11-28T12:00:00Z\""
        + ",\"id\":\"https://city.example/evaluations/built-1\""
        + extra
        + "}";
  }

  static String pinnedProfile() {
    ArtifactRef ref = appendix.profileRef();
    return "\"profile\":{\"id\":\""
        + ref.id()
        + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
        + ref.digest().value()
        + "\"}}";
  }

  static BuildBody read(String json) {
    BuildBodyReader.Read read =
        BuildBodyReader.read(
            json.getBytes(StandardCharsets.UTF_8),
            false,
            Clock.fixed(NOW, ZoneOffset.UTC),
            UUID::randomUUID);
    assertThat(read).isInstanceOf(BuildBodyReader.Read.Valid.class);
    return ((BuildBodyReader.Read.Valid) read).body();
  }

  BuildOutcome build(RequestBuilder builder, String json) throws InterruptedException {
    return builder.build(read(json), ORG, null, Allowance.NONE, "req-1");
  }

  static BuildOutcome.Decided decided(BuildOutcome outcome) {
    assertThat(outcome).isInstanceOf(BuildOutcome.Decided.class);
    return (BuildOutcome.Decided) outcome;
  }

  static EvaluationRequest request(BuildOutcome.Decided decided) {
    return EvaluationRequest.read(requestBytes(decided)).value();
  }

  static byte[] requestBytes(BuildOutcome.Decided decided) {
    return java.util.Objects.requireNonNull(decided.decided().requestJson());
  }

  // --- AC-10, AC-11: profile -------------------------------------------------------------------

  @Test
  void buildsByProfileIdAndDigestAndDecidesFit() throws Exception {
    byte[] report = appendix.report("https://validator.example/reports/1");
    String hex = ofc.listReport(report, "2026-11-02T10:00:00Z", null);

    BuildOutcome.Decided decided = decided(build(builder(), body(pinnedProfile(), "")));

    FitnessDecision decision = decided.decided().decision();
    assertThat(decision.result()).hasToString("FIT");
    assertThat(decision.limitations().getFirst())
        .isEqualTo(
            "Evidence set discovered by the evaluator: every report the deployment's OFF Catalogue"
                + " listed for assetId "
                + ASSET
                + " at 2026-11-28T12:00:03Z, withdrawn reports included, with validFrom at or"
                + " before evaluatedAt; no other source was searched.");
    assertThat(decision.limitations()).hasSize(2);
    EvaluationRequest request = request(decided);
    // AC-15: the root-relative href appended to the base, the path prefix kept
    assertThat(request.reportResources())
        .containsExactly(
            new ArtifactRef(ofc.base() + "artifacts/sha256/" + hex, Digests.sha256(report)));
    assertThat(request.purpose()).isEqualTo(PURPOSE);
    assertThat(request.trustPolicy()).isEqualTo(appendix.policyRef());
    assertThat(request.requiredExtensions()).isNull();
    // AC-20: the JCS bytes, pinned by the decision
    assertThat(decision.request())
        .isEqualTo(
            new ArtifactRef(
                "https://city.example/evaluations/built-1", Digests.sha256(requestBytes(decided))));
    DiscoveryRecord discovery = decided.discovery();
    assertThat(discovery.purpose()).isNull();
    assertThat(discovery.assetId()).isEqualTo(ASSET);
    assertThat(discovery.searchedAt()).isEqualTo(Instant.parse("2026-11-28T12:00:03Z"));
    assertThat(discovery.pages()).isEqualTo(1);
    assertThat(discovery.listed()).isEqualTo(1);
    assertThat(discovery.pinned()).isEqualTo(1);
    assertThat(discovery.notYetValid()).isZero();
    assertThat(discovery.withdrawnPinned()).isZero();
    assertThat(discovery.stopped()).isFalse();
    // AC-13: the search page with withdrawn=include and limit=1000; AC-34: the request id
    String search =
        "/ofc/v1/reports?assetId=https%3A%2F%2Fdata.city.example%2Fbuildings&withdrawn=include&limit=1000";
    assertThat(ofc.targets).contains(search);
    assertThat(ofc.requestIds.get(search)).isEqualTo("req-1");
    assertThat(searches).containsExactly("reports:ok");
  }

  // PROJ-17, AC-1, EC-3: a build prepares each report once and keeps its discovery statement
  @Test
  void proj17ABuiltEvaluationPreparesEachReportOnce() throws Exception {
    byte[] first = appendix.report("https://validator.example/reports/1");
    byte[] second = appendix.report("https://validator.example/reports/2");
    ofc.listReport(first, "2026-11-02T10:00:00Z", null);
    ofc.listReport(second, "2026-11-02T10:00:00Z", null);

    try (PreparationCounter counter = new PreparationCounter()) {
      BuildOutcome.Decided decided = decided(build(builder(), body(pinnedProfile(), "")));

      assertThat(counter.work(first)).isEqualTo(new PreparationCounter.Work(1, 1, 1));
      assertThat(counter.work(second)).isEqualTo(new PreparationCounter.Work(1, 1, 1));
      assertThat(decided.decided().record().reports())
          .extracting(EvaluationRecord.ReportEntry::status)
          .containsExactly(
              EvaluationRecord.ReportStatus.ACCEPTED, EvaluationRecord.ReportStatus.ACCEPTED);
      assertThat(decided.decided().decision().limitations().getFirst())
          .startsWith("Evidence set discovered by the evaluator:");
    }
  }

  @Test
  void buildsByPurposeWhenExactlyOneProfileServesIt() throws Exception {
    ofc.profiles.add(
        new StubOfc.Profile(
            appendix.profileRef().id(), "1.0.0", appendix.profileRef().digest().value()));
    ofc.listReport(
        appendix.report("https://validator.example/reports/1"), "2026-11-02T10:00:00Z", null);

    BuildOutcome.Decided decided =
        decided(build(builder(), body("\"purpose\":\"" + PURPOSE + "\"", "")));

    assertThat(decided.decided().decision().result()).hasToString("FIT");
    assertThat(decided.discovery().purpose()).isEqualTo(PURPOSE);
    assertThat(request(decided).profile()).isEqualTo(appendix.profileRef());
    String search = "/ofc/v1/profiles?purpose=https%3A%2F%2Fpurposes.example.org%2F3d-city-model";
    assertThat(ofc.targets).contains(search);
    assertThat(ofc.requestIds.get(search)).isEqualTo("req-1");
    assertThat(searches).containsExactly("profiles:ok", "reports:ok");
  }

  @Test
  void severalProfilesForThePurposeAreAmbiguousOverPages() throws Exception {
    ofc.pageSize = 1;
    String b = "b".repeat(64);
    String a = "a".repeat(64);
    ofc.profiles.add(new StubOfc.Profile("https://profiles.example.org/z", "2", b));
    ofc.profiles.add(new StubOfc.Profile("https://profiles.example.org/z", "1", a));
    ofc.profiles.add(new StubOfc.Profile("https://profiles.example.org/a", "9", b));

    BuildOutcome outcome = build(builder(), body("\"purpose\":\"" + PURPOSE + "\"", ""));

    assertThat(outcome).isInstanceOf(BuildOutcome.ProfileAmbiguous.class);
    assertThat(((BuildOutcome.ProfileAmbiguous) outcome).versions())
        .extracting(p -> p.id() + " " + p.version() + " " + p.digest().value().charAt(0))
        .containsExactly(
            "https://profiles.example.org/a 9 b",
            "https://profiles.example.org/z 1 a",
            "https://profiles.example.org/z 2 b");
    assertThat(ofc.targets.stream().filter(t -> t.startsWith("/ofc/v1/reports"))).isEmpty();
  }

  @Test
  void noProfileForThePurposeIsNotFound() throws Exception {
    BuildOutcome outcome = build(builder(), body("\"purpose\":\"" + PURPOSE + "\"", ""));

    assertThat(outcome).isEqualTo(new BuildOutcome.ProfileNotFound(List.of()));
  }

  @Test
  void aProfileNoSourceHoldsIsNotFoundWithEachAnswer() throws Exception {
    ofc.remove(appendix.profileRef().digest().value());

    BuildOutcome outcome = build(builder(), body(pinnedProfile(), ""));

    assertThat(outcome).isInstanceOf(BuildOutcome.ProfileNotFound.class);
    assertThat(((BuildOutcome.ProfileNotFound) outcome).asked())
        .extracting(a -> a.source() + ":" + a.answer().name())
        .containsExactly("ofc:not-found");
  }

  @Test
  void aDeletedProfileFoundByPurposeIsNotFound() throws Exception {
    String hex = appendix.profileRef().digest().value();
    ofc.profiles.add(new StubOfc.Profile(appendix.profileRef().id(), "1.0.0", hex));
    ofc.override(
        "/ofc/artifacts/sha256/" + hex,
        StubOfc.Canned.of(410, "{\"deletedAt\":\"2026-11-20T00:00:00Z\",\"reason\":\"legal\"}"));

    BuildOutcome outcome = build(builder(), body("\"purpose\":\"" + PURPOSE + "\"", ""));

    assertThat(outcome).isInstanceOf(BuildOutcome.ProfileNotFound.class);
    assertThat(((BuildOutcome.ProfileNotFound) outcome).asked().getFirst().answer())
        .isInstanceOf(Answer.Deleted.class);
  }

  @Test
  void aProfileTheOfcCannotServeIsOfcUnavailable() throws Exception {
    ofc.override(
        "/ofc/artifacts/sha256/" + appendix.profileRef().digest().value(),
        StubOfc.Canned.of(503, "{}"));

    assertThat(build(builder(), body(pinnedProfile(), "")))
        .isInstanceOf(BuildOutcome.OfcUnavailable.class);
  }

  @Test
  void aProfileOffCoreRefusesIsBuildInvalidUnderProfile() throws Exception {
    byte[] notAProfile = "{\"type\":\"FitnessProfile\"}".getBytes(StandardCharsets.UTF_8);
    String hex = ofc.put(notAProfile);
    String profile =
        "\"profile\":{\"id\":\"https://profiles.example.org/broken\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
            + hex
            + "\"}}";

    BuildOutcome outcome = build(builder(), body(profile, ""));

    assertThat(outcome).isInstanceOf(BuildOutcome.Invalid.class);
    assertThat(((BuildOutcome.Invalid) outcome).violations())
        .allSatisfy(v -> assertThat(v.pointer()).startsWith("/profile"))
        .isNotEmpty();
  }

  // --- AC-13 to AC-17: reports -----------------------------------------------------------------

  @Test
  void withdrawnAndEquivocatingReportsArePinnedAndLaterOnesLeftOut() throws Exception {
    String id = "https://validator.example/reports/same";
    ofc.listReport(appendix.report(id), "2026-11-02T10:00:00Z", null);
    ofc.listReport(
        appendix.report(id, "986", "1000", "0.986", appendix.signer), "2026-11-02T10:00:00Z", null);
    ofc.listReport(
        appendix.report("https://validator.example/reports/withdrawn"),
        "2026-11-02T10:00:00Z",
        "2026-11-20T10:00:00Z");
    ofc.listReport(
        appendix.report("https://validator.example/reports/later"), "2026-11-28T12:00:01Z", null);

    BuildOutcome.Decided decided = decided(build(builder(), body(pinnedProfile(), "")));

    EvaluationRequest request = request(decided);
    assertThat(request.reportResources()).hasSize(3);
    List<String> digests = request.reportResources().stream().map(r -> r.digest().value()).toList();
    assertThat(digests).isSorted();
    DiscoveryRecord discovery = decided.discovery();
    assertThat(discovery.listed()).isEqualTo(4);
    assertThat(discovery.pinned()).isEqualTo(3);
    assertThat(discovery.notYetValid()).isEqualTo(1);
    assertThat(discovery.withdrawnPinned()).isEqualTo(1);
    List<String> reasons = new ArrayList<>();
    for (EvaluationRecord.ReportEntry entry : decided.decided().record().reports()) {
      reasons.addAll(entry.reasons());
    }
    assertThat(reasons).contains("REPORT_ID_EQUIVOCATION");
  }

  @Test
  void readsEveryPageWithTheCursorAtTheBaseAndIgnoresTheListingOrder() throws Exception {
    ofc.pageSize = 2;
    for (int i = 0; i < 5; i++) {
      ofc.listReport(
          appendix.report("https://validator.example/reports/" + i), "2026-11-02T10:00:00Z", null);
    }
    BuildOutcome.Decided first = decided(build(builder(), body(pinnedProfile(), "")));
    assertThat(first.discovery().pages()).isEqualTo(3);
    assertThat(ofc.targets)
        .contains(
            "/ofc/v1/reports?assetId=https%3A%2F%2Fdata.city.example%2Fbuildings&withdrawn=include&limit=1000&cursor=c%3D2",
            "/ofc/v1/reports?assetId=https%3A%2F%2Fdata.city.example%2Fbuildings&withdrawn=include&limit=1000&cursor=c%3D4");

    // AC-26: the same body and content in another order give the same bytes
    java.util.Collections.reverse(ofc.reports);
    ofc.pageSize = 1000;
    BuildOutcome.Decided second = decided(build(builder(), body(pinnedProfile(), "")));
    assertThat(requestBytes(second)).isEqualTo(requestBytes(first));
    assertThat(second.decided().decision().result()).isEqualTo(first.decided().decision().result());
  }

  /**
   * PROJ-16, AC-1: six listed items on three pages, with an eligible report on each page, a report
   * that is not yet valid and one digest listed twice on different pages.
   *
   * @return the pins the fixture must give, derived from the report bytes, in digest order
   */
  private List<ArtifactRef> listOverThreePages() {
    ofc.pageSize = 2;
    byte[] passing = appendix.report("https://validator.example/reports/passing");
    byte[] boundary = appendix.report("https://validator.example/reports/boundary");
    byte[] withdrawn = appendix.report("https://validator.example/reports/withdrawn");
    byte[] negative =
        appendix.report(
            "https://validator.example/reports/negative", "900", "1000", "0.900", appendix.signer);
    // page 1
    ofc.listReport(passing, "2026-11-02T10:00:00Z", null);
    ofc.listReport(
        appendix.report("https://validator.example/reports/later"), "2026-11-28T12:00:01Z", null);
    // page 2: the first report again, and one valid from evaluatedAt itself (EC-2)
    ofc.listReport(passing, "2026-11-02T10:00:00Z", null);
    ofc.listReport(boundary, "2026-11-28T12:00:00Z", null);
    // page 3
    ofc.listReport(negative, "2026-11-02T10:00:00Z", null);
    ofc.listReport(withdrawn, "2026-11-02T10:00:00Z", "2026-11-20T10:00:00Z");
    return List.of(passing, boundary, withdrawn, negative).stream()
        .map(Digests::sha256)
        .map(digest -> new ArtifactRef(ofc.base() + "artifacts/sha256/" + digest.value(), digest))
        .sorted(Comparator.comparing(ref -> ref.digest().value()))
        .toList();
  }

  private static void assertExactPins(BuildOutcome.Decided built, List<ArtifactRef> expected) {
    assertThat(request(built).reportResources()).containsExactlyElementsOf(expected);
  }

  @Test
  void proj16Ac1EveryEligibleReportOfAllPagesIsPinnedOnceInDigestOrder() throws Exception {
    List<ArtifactRef> expected = listOverThreePages();

    BuildOutcome.Decided first = decided(build(builder(), body(pinnedProfile(), "")));

    assertExactPins(first, expected);
    assertThat(first.discovery().pages()).isEqualTo(3);
    assertThat(first.discovery().listed()).isEqualTo(6);
    assertThat(first.discovery().notYetValid()).isEqualTo(1);

    // the same reports in every rotated listing order, so that each one is listed on each page
    for (int i = 1; i < ofc.reports.size(); i++) {
      ofc.reports.add(ofc.reports.removeFirst());
      BuildOutcome.Decided again = decided(build(builder(), body(pinnedProfile(), "")));
      assertThat(again.discovery().pages()).isEqualTo(3);
      assertExactPins(again, expected);
      assertThat(requestBytes(again)).isEqualTo(requestBytes(first));
    }
  }

  @Test
  void proj16Ac4TheExactPinCheckFailsOnAMissingLaterPagePin() throws Exception {
    List<ArtifactRef> expected = listOverThreePages();
    // the last page is still read, for the report listed after the omitted one
    String missing = ofc.reports.remove(4).digest();

    BuildOutcome.Decided built = decided(build(builder(), body(pinnedProfile(), "")));

    assertThat(built.discovery().pages()).isEqualTo(3);
    assertThatThrownBy(() -> assertExactPins(built, expected))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("could not find the following elements")
        .hasMessageContaining(missing);
  }

  @Test
  void anAbsoluteHrefIsKeptAndADuplicateDigestPinnedOnce() throws Exception {
    byte[] report = appendix.report("https://validator.example/reports/1");
    String hex = ofc.listReport(report, "2026-11-02T10:00:00Z", null);
    ofc.reports.add(
        new StubOfc.Item(
            hex,
            "https://public.example/ofc/artifacts/sha256/" + hex,
            "2026-11-02T10:00:00Z",
            null));

    BuildOutcome.Decided decided = decided(build(builder(), body(pinnedProfile(), "")));

    assertThat(request(decided).reportResources()).hasSize(1);
    assertThat(request(decided).reportResources().getFirst().id())
        .isEqualTo(ofc.base() + "artifacts/sha256/" + hex);
    assertThat(decided.discovery().listed()).isEqualTo(2);
  }

  @Test
  void noReportsGiveAnEmptySetWithTheLine() throws Exception {
    BuildOutcome.Decided decided = decided(build(builder(), body(pinnedProfile(), "")));

    assertThat(request(decided).reportResources()).isEmpty();
    assertThat(decided.discovery().listed()).isZero();
    assertThat(decided.decided().decision().limitations().getFirst())
        .startsWith("Evidence set discovered by the evaluator");
  }

  @Test
  void moreThanTenThousandReportsStopTheSearchWithResourceLimit() throws Exception {
    for (int i = 0; i < 10_500; i++) {
      String hex = String.format("%064x", i + 1);
      ofc.reports.add(
          new StubOfc.Item(hex, "/artifacts/sha256/" + hex, "2026-11-02T10:00:00Z", null));
    }
    for (int i = 0; i < 1_000; i++) {
      String hex = String.format("%064x", 100_000 + i);
      ofc.reports.add(
          new StubOfc.Item(hex, "/artifacts/sha256/" + hex, "2026-11-02T10:00:00Z", null));
    }

    BuildOutcome.Decided decided = decided(build(builder(), body(pinnedProfile(), "")));

    assertThat(decided.discovery().stopped()).isTrue();
    assertThat(decided.discovery().pages()).isEqualTo(11);
    assertThat(decided.discovery().pinned()).isEqualTo(11_000);
    FitnessDecision decision = decided.decided().decision();
    assertThat(decision.errors()).extracting(e -> e.code()).containsExactly("RESOURCE_LIMIT");
    assertThat(decision.limitations().getFirst())
        .endsWith(
            "no other source was searched; the search stopped after more than 10,000 reports.");
    assertThat(ofc.targets.stream().filter(t -> t.contains("cursor=c%3D11000"))).isEmpty();
  }

  @Test
  void aFailingPageIsOfcUnavailableAndNeverAPartialSet() throws Exception {
    ofc.pageSize = 1;
    for (int i = 0; i < 3; i++) {
      ofc.listReport(
          appendix.report("https://validator.example/reports/" + i), "2026-11-02T10:00:00Z", null);
    }
    String second =
        "/ofc/v1/reports?assetId=https%3A%2F%2Fdata.city.example%2Fbuildings&withdrawn=include&limit=1000&cursor=c%3D1";
    for (StubOfc.Canned answer :
        List.of(
            StubOfc.Canned.of(500, "{}"),
            StubOfc.Canned.of(202, "{\"items\":[]}"),
            StubOfc.Canned.of(200, "{\"items\":{}}"),
            StubOfc.Canned.of(200, "not json"),
            StubOfc.Canned.of(200, "{\"items\":[],\"next\":\"/ofc/v1/reports?x=1\"}"),
            StubOfc.Canned.of(200, "{\"items\":[],\"next\":5}"),
            StubOfc.Canned.of(200, "{\"items\":[1]}"),
            StubOfc.Canned.of(
                200,
                "{\"items\":[{\"digest\":{\"algorithm\":\"sha-256\",\"value\":\"ab\"},\"href\":\"/a\",\"validFrom\":\"2026-11-02T10:00:00Z\"}]}"),
            StubOfc.Canned.of(
                200,
                "{\"items\":[{\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
                    + "a".repeat(64)
                    + "\"},\"href\":\"relative/path\",\"validFrom\":\"2026-11-02T10:00:00Z\"}]}"),
            StubOfc.Canned.of(
                200,
                "{\"items\":[{\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
                    + "a".repeat(64)
                    + "\"},\"href\":\"/a\",\"validFrom\":\"yesterday\"}]}"),
            StubOfc.Canned.of(
                200,
                "{\"items\":[{\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
                    + "a".repeat(64)
                    + "\"},\"href\":\"/a\",\"validFrom\":\"2026-11-02T10:00:00Z\",\"withdrawnAt\":1}]}"),
            new StubOfc.Canned(
                301, new byte[0], Map.of("Location", "https://elsewhere.example/")))) {
      ofc.override(second, answer);
      assertThat(build(builder(), body(pinnedProfile(), "")))
          .as(new String(answer.body(), StandardCharsets.UTF_8))
          .isInstanceOf(BuildOutcome.OfcUnavailable.class);
    }
    assertThat(searches).contains("reports:unavailable", "reports:invalid");
  }

  @Test
  void anOfcThatIsGoneIsOfcUnavailable() throws Exception {
    ofc.stop();

    assertThat(build(builder(), body(pinnedProfile(), "")))
        .isInstanceOf(BuildOutcome.OfcUnavailable.class);
    assertThat(build(builder(), body("\"purpose\":\"" + PURPOSE + "\"", "")))
        .isInstanceOf(BuildOutcome.OfcUnavailable.class);
  }

  // --- AC-19: one deadline ---------------------------------------------------------------------

  @Test
  void theDeadlinePassingDuringDiscoveryIsOfcUnavailable() throws Exception {
    ofc.pageSize = 1;
    for (int i = 0; i < 3; i++) {
      ofc.listReport(
          appendix.report("https://validator.example/reports/" + i), "2026-11-02T10:00:00Z", null);
    }
    ofc.onRequest =
        () -> {
          if (ofc.targets.getLast().startsWith("/ofc/v1/reports")) {
            clock.advance(Duration.ofSeconds(20));
          }
        };

    BuildOutcome outcome =
        build(
            builder(
                true,
                BuildPolicies.file(appendix.policyRef(), appendix.policy),
                Duration.ofSeconds(30)),
            body(pinnedProfile(), ""));

    assertThat(outcome).isEqualTo(new BuildOutcome.OfcUnavailable("deadline"));
  }

  @Test
  void theDeadlinePassingDuringResolutionIsResourceLimitWithTheDiscoveryLine() throws Exception {
    ofc.listReport(
        appendix.report("https://validator.example/reports/1"), "2026-11-02T10:00:00Z", null);
    String reportPath = "/ofc/artifacts/sha256/" + ofc.reports.getFirst().digest();
    ofc.onRequest =
        () -> {
          if (ofc.targets.getLast().equals(reportPath)) {
            clock.advance(Duration.ofSeconds(61));
          }
        };

    BuildOutcome.Decided decided =
        decided(
            build(
                builder(
                    true,
                    BuildPolicies.file(appendix.policyRef(), appendix.policy),
                    Duration.ofSeconds(60)),
                body(pinnedProfile(), "")));

    FitnessDecision decision = decided.decided().decision();
    assertThat(decision.errors()).extracting(e -> e.code()).containsExactly("RESOURCE_LIMIT");
    assertThat(decision.limitations())
        .containsExactly(
            RequestBuilder.discoveryLine(ASSET, Instant.parse("2026-11-28T12:00:03Z"), false),
            "No revocation channel was checked.");
  }

  // --- AC-5 to AC-9 ----------------------------------------------------------------------------

  @Test
  void refusalsBeforeTheOfcIsAsked() throws Exception {
    assertThat(
            builder()
                .build(
                    read(body(pinnedProfile(), "")),
                    ORG,
                    Instant.parse("2026-11-28T11:00:00Z"),
                    Allowance.NONE,
                    null))
        .isInstanceOf(BuildOutcome.DecidedAtBeforeEvaluatedAt.class);
    String future =
        body(pinnedProfile(), "").replace("2026-11-28T12:00:00Z", "2026-11-28T13:00:00Z");
    assertThat(build(builder(), future)).isInstanceOf(BuildOutcome.EvaluatedAtInFuture.class);
    assertThat(
            build(
                builder(
                    false,
                    BuildPolicies.file(appendix.policyRef(), appendix.policy),
                    Duration.ofMinutes(2)),
                body(pinnedProfile(), "")))
        .isInstanceOf(BuildOutcome.OfcNotConfigured.class);
    assertThat(
            build(
                builder(true, (o, n) -> new BuildPolicies.Lookup.NotFound(), Duration.ofMinutes(2)),
                body(pinnedProfile(), "")))
        .isInstanceOf(BuildOutcome.PolicyNotFound.class);
    assertThat(
            build(
                builder(true, (o, n) -> new BuildPolicies.Lookup.Retired(), Duration.ofMinutes(2)),
                body(pinnedProfile(), "")))
        .isInstanceOf(BuildOutcome.PolicyRetired.class);
    assertThat(
            build(
                builder(
                    true,
                    (o, n) ->
                        new BuildPolicies.Lookup.Found(appendix.policyRef(), new byte[] {'{', '}'}),
                    Duration.ofMinutes(2)),
                body(pinnedProfile(), "")))
        .isInstanceOf(BuildOutcome.Invalid.class);
    assertThat(ofc.targets).isEmpty();
  }

  // --- AC-25, EC-10 ----------------------------------------------------------------------------

  @Test
  void theReturnedRequestReRunsToTheSameDecision() throws Exception {
    ofc.listReport(
        appendix.report("https://validator.example/reports/1"), "2026-11-02T10:00:00Z", null);
    RequestBuilder builder = builder();
    BuildOutcome.Decided built = decided(build(builder, body(pinnedProfile(), "")));
    PolicyFiles files =
        new PolicyFiles(
            Set.of(appendix.policyRef()), Map.of(appendix.policyRef(), appendix.policy));
    EvaluationService service =
        new EvaluationService(
            new Resolver(settings(Duration.ofMinutes(2)), RULES, LOOPBACK, files, clock),
            files,
            definitions,
            new Evaluator("https://ova.test/ova", "1.0.0"),
            clock,
            UUID::randomUUID);

    EvaluationResult rerun =
        service.evaluate(
            new EvaluationInput(requestBytes(built), List.of(), ORG, null), Allowance.NONE);

    FitnessDecision again = ((EvaluationResult.Decided) rerun).decision();
    FitnessDecision first = built.decided().decision();
    assertThat(again.result()).isEqualTo(first.result());
    assertThat(again.request()).isEqualTo(first.request());
    assertThat(again.requirementResults()).isEqualTo(first.requirementResults());
    assertThat(again.limitations().subList(1, again.limitations().size()))
        .isEqualTo(first.limitations().subList(1, first.limitations().size()));
    assertThat(again.limitations().getFirst())
        .isEqualTo(org.openfitnessframework.off.core.eval.Evaluator.SUBMITTED_ONLY);
  }

  @Test
  void anotherScopeIsPassedOnForTheEvaluationToDecide() throws Exception {
    BuildOutcome.Decided decided =
        decided(build(builder(), body(pinnedProfile(), ",\"scope\":{\"kind\":\"partial\"}")));

    assertThat(decided.decided().decision().errors()).isNotEmpty();
    assertThat(new String(requestBytes(decided), StandardCharsets.UTF_8))
        .contains("\"scope\":{\"kind\":\"partial\"}");
  }

  @Test
  void pageBytesAreGivenBack() throws Exception {
    ofc.listReport(
        appendix.report("https://validator.example/reports/1"), "2026-11-02T10:00:00Z", null);
    AtomicLong held = new AtomicLong();
    AtomicLong most = new AtomicLong();
    Allowance counting =
        new Allowance() {
          @Override
          public void take(long bytes) {
            most.accumulateAndGet(held.addAndGet(bytes), Math::max);
          }

          @Override
          public void give(long bytes) {
            held.addAndGet(-bytes);
          }
        };
    OfcDiscovery discovery =
        new OfcDiscovery(
            FetchLocation.base(ofc.base(), RULES),
            RULES,
            LOOPBACK,
            Duration.ofSeconds(5),
            clock,
            CoreMetrics.NONE);

    OfcDiscovery.Search<OfcDiscovery.Reports> search =
        discovery.reports(
            ASSET, Instant.parse("2026-11-28T12:00:00Z"), counting, null, NOW.plusSeconds(60));

    assertThat(search).isInstanceOf(OfcDiscovery.Search.Found.class);
    assertThat(most.get()).isPositive();
    assertThat(held.get()).isZero();
    assertThat(discovery.base().toString()).endsWith("/ofc/");
  }

  @Test
  void cursorsAreTakenFromNextLinksOnly() {
    assertThat(OfcDiscovery.cursorOf("/v1/reports?assetId=a&cursor=abc%2B1+2"))
        .isEqualTo("abc+1+2");
    assertThat(OfcDiscovery.cursorOf("https://x.example/v1/reports?cursor=a#frag")).isEqualTo("a");
    assertThat(OfcDiscovery.cursorOf("/v1/reports")).isNull();
    assertThat(OfcDiscovery.cursorOf("/v1/reports?cursor=")).isNull();
    assertThat(OfcDiscovery.cursorOf("/v1/reports?cursor")).isNull();
    assertThat(OfcDiscovery.cursorOf("/v1/reports?cursor=a&cursor=b")).isNull();
    assertThat(OfcDiscovery.cursorOf("/v1/reports?cursor=%zz")).isNull();
    assertThat(OfcDiscovery.cursorOf("/v1/reports?cursor=%2")).isNull();
    assertThat(OfcDiscovery.cursorOf("/v1/reports?cursor=é")).isNull();
    assertThat(OfcDiscovery.time("2026-11-02t10:00:00.5z"))
        .isEqualTo(Instant.parse("2026-11-02T10:00:00.5Z"));
    assertThat(OfcDiscovery.time("2026-11-02T10:00:00+01:00"))
        .isEqualTo(Instant.parse("2026-11-02T09:00:00Z"));
    assertThat(OfcDiscovery.time("x")).isNull();
  }

  /** A clock tests move by hand. */
  static final class MutableClock extends Clock {
    private volatile Instant now;

    MutableClock(Instant now) {
      this.now = now;
    }

    synchronized void advance(Duration duration) {
      now = now.plus(duration);
    }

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
      return now;
    }
  }
}
