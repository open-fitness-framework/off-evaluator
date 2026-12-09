package org.openfitnessframework.off.evaluator.resolve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.openfitnessframework.off.evaluator.resolve.Fixtures.LOOPBACK;
import static org.openfitnessframework.off.evaluator.resolve.Fixtures.RULES;
import static org.openfitnessframework.off.evaluator.resolve.Fixtures.bytes;
import static org.openfitnessframework.off.evaluator.resolve.Fixtures.hex;
import static org.openfitnessframework.off.evaluator.resolve.Fixtures.ref;
import static org.openfitnessframework.off.evaluator.resolve.Fixtures.settings;

import java.io.IOException;
import java.net.ServerSocket;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.resolve.VerifiedResolution;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;
import org.openfitnessframework.off.evaluator.resolve.StubServer.Reply;

/** The resolver against stub OFC, mirrors and {@code id} location (PROJ-6). */
class ResolverTest {

  private static final String ORG = "org-a";

  private final byte[] profile = bytes("{\"profile\":1}");
  private final byte[] policy = bytes("{\"policy\":1}");
  private final byte[] report = bytes("{\"report\":1}");

  private StubServer ofc;
  private StubServer mirror1;
  private StubServer mirror2;
  private StubServer ids;
  private final List<String> policyLookups = new ArrayList<>();
  private final TrustPolicySource store =
      (organisation, ref) -> {
        policyLookups.add(organisation + " " + ref.id());
        return ORG.equals(organisation) && ref.equals(ref("https://org.test/policy", policy))
            ? Optional.of(policy)
            : Optional.empty();
      };

  @BeforeEach
  void start() throws IOException {
    ofc = new StubServer();
    mirror1 = new StubServer();
    mirror2 = new StubServer();
    ids = new StubServer();
  }

  @AfterEach
  void stop() {
    ofc.close();
    mirror1.close();
    mirror2.close();
    ids.close();
  }

  private String ofcBase() {
    return ofc.base("ofc.test") + "ofc/";
  }

  private String idBase() {
    return ids.base("ids.test");
  }

  private ResolverSettings all() {
    return settings(
        ofcBase(),
        List.of(mirror1.base("mirror1.test"), mirror2.base("mirror2.test")),
        List.of(idBase()));
  }

  private Resolver resolver(ResolverSettings settings) {
    return new Resolver(settings, RULES, LOOPBACK, store, Clock.systemUTC());
  }

  private ArtifactRef profileRef() {
    return ref("https://cat.test/profile", profile);
  }

  private ArtifactRef policyRef() {
    return ref("https://org.test/policy", policy);
  }

  private ArtifactRef reportRef() {
    return ref(idBase() + "reports/r.jwt", report);
  }

  private PinnedArtifacts pinned(ArtifactRef... reports) {
    return new PinnedArtifacts(profileRef(), policyRef(), List.of(reports));
  }

  private static ResolveResult.Completed completed(ResolveResult result) {
    assertThat(result).isInstanceOf(ResolveResult.Completed.class);
    return (ResolveResult.Completed) result;
  }

  private static RecordEntry entry(ResolveResult.Completed result, int index) {
    return result.record().entries().get(index);
  }

  private static AskedSource asked(String source, Answer answer) {
    return new AskedSource(source, answer);
  }

  private static Answer notFound() {
    return new Answer.NotFound();
  }

  private static Answer unavailable(String cause) {
    return new Answer.Unavailable(cause);
  }

  private static Outcome resolved(String source) {
    return new Outcome.Resolved(source, false);
  }

  // AC-3, AC-5, AC-18, EC-6
  @Test
  void withoutNetworkSourcesOnlySuppliedFilesAndTheStoreAreUsed() {
    Resolver resolver = resolver(ResolverSettings.offline());
    ResolveResult.Completed result = completed(resolver.resolve(ORG, List.of(profile), pinned()));

    assertThat(result.record().entries()).hasSize(2);
    assertThat(entry(result, 0).role()).isEqualTo(Role.PROFILE);
    assertThat(entry(result, 0).ref()).isEqualTo(profileRef());
    assertThat(entry(result, 0).outcome()).isEqualTo(resolved("supplied"));
    assertThat(entry(result, 0).asked()).isEmpty();
    assertThat(entry(result, 1).role()).isEqualTo(Role.TRUST_POLICY);
    assertThat(entry(result, 1).outcome()).isEqualTo(resolved("policy-store"));
    assertThat(result.artifacts().bytes(profileRef())).contains(profile);
    assertThat(result.artifacts().bytes(policyRef())).contains(policy);
    assertThat(result.artifacts().count()).isEqualTo(2);
    assertThat(result.artifacts().totalBytes()).isEqualTo(profile.length + policy.length);
    assertThat(result.record().unusedFiles()).isEmpty();
  }

  // AC-3: reports not supplied are missing, with only the sources that exist
  @Test
  void withoutNetworkSourcesAReportNotSuppliedIsMissing() {
    ResolveResult.Completed result =
        completed(
            resolver(ResolverSettings.offline())
                .resolve(ORG, List.of(profile), pinned(reportRef())));
    assertThat(entry(result, 2).role()).isEqualTo(Role.REPORT);
    assertThat(entry(result, 2).outcome()).isEqualTo(new Outcome.Missing());
    assertThat(entry(result, 2).asked()).containsExactly(asked("supplied", notFound()));
    assertThat(result.artifacts().bytes(reportRef())).isEmpty();
  }

  // AC-4, AC-9, AC-18, AC-19
  @Test
  void theOfcIsAskedByDigestUnderTheBaseAndItsContentTypeIsIgnored() {
    ofc.artifact("/ofc/", profile).artifact("/ofc/", report);
    ResolveResult.Completed result =
        completed(resolver(all()).resolve(ORG, List.of(), pinned(reportRef())));

    assertThat(ofc.requests)
        .containsExactlyInAnyOrder(
            "/ofc/artifacts/sha256/" + hex(profile), "/ofc/artifacts/sha256/" + hex(report));
    assertThat(entry(result, 0).outcome()).isEqualTo(resolved("ofc"));
    assertThat(entry(result, 0).asked()).isEmpty();
    assertThat(entry(result, 2).outcome()).isEqualTo(resolved("ofc"));
    assertThat(mirror1.requests).isEmpty();
    assertThat(ids.requests).isEmpty();
    assertThat(policyLookups).containsExactly(ORG + " https://org.test/policy");
  }

  // AC-5, EC-2
  @Test
  void aSuppliedFileWinsAndNoNetworkSourceIsAsked() {
    ofc.artifact("/ofc/", profile);
    ResolveResult.Completed result =
        completed(resolver(all()).resolve(ORG, List.of(profile), pinned()));
    assertThat(entry(result, 0).outcome()).isEqualTo(resolved("supplied"));
    assertThat(ofc.requests).isEmpty();
  }

  // AC-6: unmatched and oversized files are unused; an oversized file is too-large
  @Test
  void unmatchedAndOversizedSuppliedFilesAreListedAsUnused() {
    byte[] other = bytes("unrelated");
    byte[] huge = new byte[Resolver.MAX_ARTIFACT_BYTES + 1];
    ArtifactRef hugeRef = ref("https://cat.test/huge", huge);
    ResolveResult.Completed result =
        completed(
            resolver(settings(ofcBase(), List.of(), List.of()))
                .resolve(ORG, List.of(profile, other, huge), pinned(hugeRef)));

    assertThat(result.record().unusedFiles())
        .containsExactly(
            new UnusedFile(Digests.sha256(other), other.length),
            new UnusedFile(Digests.sha256(huge), huge.length));
    assertThat(entry(result, 2).asked())
        .containsExactly(asked("supplied", new Answer.TooLarge()), asked("ofc", notFound()));
    assertThat(entry(result, 2).outcome()).isEqualTo(new Outcome.Missing());
  }

  // AC-7: the trust policy only from the store, never from supplied files or the OFC
  @Test
  void theTrustPolicyComesOnlyFromTheStore() {
    ofc.artifact("/ofc/", policy);
    ResolveResult.Completed result =
        completed(resolver(all()).resolve("org-b", List.of(policy), pinned()));

    assertThat(entry(result, 1).outcome()).isEqualTo(new Outcome.Missing());
    assertThat(entry(result, 1).asked()).containsExactly(asked("policy-store", notFound()));
    assertThat(ofc.requests).doesNotContain("/ofc/artifacts/sha256/" + hex(policy));
    assertThat(result.record().unusedFiles()).hasSize(1);
    assertThat(policyLookups).containsExactly("org-b https://org.test/policy");
  }

  // AC-7: without a policy source the trust policy is missing and nothing is asked
  @Test
  void withoutAPolicySourceTheTrustPolicyIsMissing() {
    Resolver resolver =
        new Resolver(ResolverSettings.offline(), RULES, LOOPBACK, null, Clock.systemUTC());
    ResolveResult.Completed result = completed(resolver.resolve(null, List.of(policy), pinned()));
    assertThat(entry(result, 1).outcome()).isEqualTo(new Outcome.Missing());
    assertThat(entry(result, 1).asked()).isEmpty();
  }

  // AC-7: bytes from the source that do not match the pinned digest are not used
  @Test
  void storeBytesOfAnotherDigestAreNotUsed() {
    Resolver resolver =
        new Resolver(
            ResolverSettings.offline(),
            RULES,
            LOOPBACK,
            (organisation, ref) -> Optional.of(bytes("other")),
            Clock.systemUTC());
    ResolveResult.Completed result = completed(resolver.resolve(ORG, List.of(), pinned()));
    assertThat(entry(result, 1).outcome()).isEqualTo(new Outcome.Missing());
  }

  // AC-8
  @Test
  void theStoreIsNeverAskedForTheProfileOrReports() {
    resolver(all()).resolve(ORG, List.of(), pinned(reportRef()));
    assertThat(policyLookups).containsExactly(ORG + " https://org.test/policy");
  }

  // AC-10, AC-13, EC-5: 404 then the first mirror; the id location is not asked
  @Test
  void aNotFoundOfcFallsThroughToTheMirrorsInOrder() {
    mirror2.artifact("/", report);
    ids.answer("/reports/r.jwt", Reply.ok(report));
    ResolveResult.Completed result =
        completed(resolver(all()).resolve(ORG, List.of(profile), pinned(reportRef())));
    assertThat(entry(result, 2).asked())
        .containsExactly(
            asked("supplied", notFound()), asked("ofc", notFound()), asked("mirror-1", notFound()));
    assertThat(entry(result, 2).outcome()).isEqualTo(resolved("mirror-2"));
    assertThat(ids.requests).isEmpty();
  }

  // AC-11, EC-4: 410 with a well-formed body, then a mirror
  @Test
  void aDeletedArtifactCarriesItsDetailsAndAMirrorStillResolvesIt() {
    ofc.answer(
        "/ofc/artifacts/sha256/" + hex(report),
        Reply.status(
            410,
            "{\"type\":\"about:blank\",\"status\":410,\"deletedAt\":\"2026-11-01T10:00:00Z\","
                + "\"reason\":\"legal\"}"));
    mirror1.artifact("/", report);
    ResolveResult.Completed result =
        completed(resolver(all()).resolve(ORG, List.of(profile), pinned(reportRef())));
    assertThat(entry(result, 2).asked())
        .containsExactly(
            asked("supplied", notFound()),
            asked("ofc", new Answer.Deleted("2026-11-01T10:00:00Z", "legal")));
    assertThat(entry(result, 2).outcome()).isEqualTo(resolved("mirror-1"));
  }

  // AC-11: a malformed body gives deleted without details
  @Test
  void aDeletedArtifactWithAMalformedBodyHasNoDetails() {
    ofc.answer("/ofc/artifacts/sha256/" + hex(report), Reply.status(410, "{\"deletedAt\":1}"));
    ResolveResult.Completed result =
        completed(
            resolver(settings(ofcBase(), List.of(), List.of()))
                .resolve(ORG, List.of(), pinned(reportRef())));
    assertThat(entry(result, 2).asked())
        .containsExactly(asked("ofc", new Answer.Deleted(null, null)));
  }

  // AC-12: other statuses, a redirect that is not followed, connection failures
  @Test
  void otherAnswersOfTheOfcAreUnavailableWithTheirCause() throws IOException {
    ofc.answer("/ofc/artifacts/sha256/" + hex(profile), Reply.status(503));
    ofc.answer(
        "/ofc/artifacts/sha256/" + hex(report),
        Reply.status(308).withHeader("Location", mirror1.base("mirror1.test") + "x"));
    ResolveResult.Completed result =
        completed(
            resolver(settings(ofcBase(), List.of(mirror1.base("mirror1.test")), List.of()))
                .resolve(ORG, List.of(), pinned(reportRef())));
    assertThat(entry(result, 0).asked())
        .containsExactly(asked("ofc", unavailable("status 503")), asked("mirror-1", notFound()));
    assertThat(entry(result, 2).asked())
        .containsExactly(asked("ofc", unavailable("status 308")), asked("mirror-1", notFound()));
    assertThat(mirror1.requests).doesNotContain("/x");
    // at most one OFC request per artifact
    assertThat(ofc.requests).hasSize(2);
  }

  // AC-12: a 2xx other than 200 does not resolve
  @Test
  void aSuccessOtherThan200IsUnavailable() {
    ofc.answer(
        "/ofc/artifacts/sha256/" + hex(profile), new Reply(203, profile, java.util.Map.of(), 0));
    ResolveResult.Completed result =
        completed(
            resolver(settings(ofcBase(), List.of(), List.of())).resolve(ORG, List.of(), pinned()));
    assertThat(entry(result, 0).asked()).containsExactly(asked("ofc", unavailable("status 203")));
  }

  // AC-12, EC-3: the OFC is down; the mirror is still asked
  @Test
  void anOfcThatIsDownIsUnavailableConnection() throws IOException {
    int closed;
    try (ServerSocket socket = new ServerSocket(0)) {
      closed = socket.getLocalPort();
    }
    mirror1.artifact("/", profile);
    ResolveResult.Completed result =
        completed(
            resolver(
                    settings(
                        "http://ofc.test:" + closed + "/",
                        List.of(mirror1.base("mirror1.test")),
                        List.of()))
                .resolve(ORG, List.of(), pinned()));
    assertThat(entry(result, 0).asked()).containsExactly(asked("ofc", unavailable("connection")));
    assertThat(entry(result, 0).outcome()).isEqualTo(resolved("mirror-1"));
  }

  // AC-12, AC-17: an OFC host at a private address that is not allowlisted is refused
  @Test
  void anOfcAtANonPublicAddressThatIsNotAllowlistedIsRefused() {
    ResolverSettings httpsOfc =
        new ResolverSettings(
            org.openfitnessframework.off.evaluator.fetch.FetchLocation.base(
                "https://internal.test/", FetchRules.defaults()),
            List.of(),
            List.of(),
            Duration.ofSeconds(5),
            4,
            Duration.ofMinutes(1),
            1024);
    Resolver resolver =
        new Resolver(httpsOfc, FetchRules.defaults(), LOOPBACK, store, Clock.systemUTC());
    ResolveResult.Completed result = completed(resolver.resolve(ORG, List.of(), pinned()));
    assertThat(entry(result, 0).asked()).containsExactly(asked("ofc", unavailable("refused")));
  }

  // AC-12, AC-21: a fetch that takes too long is unavailable (timeout)
  @Test
  void aSlowOfcTimesOut() {
    ofc.answer("/ofc/artifacts/sha256/" + hex(profile), Reply.ok(profile).delayed(3000));
    mirror1.artifact("/", profile);
    ResolverSettings fast =
        new ResolverSettings(
            Fixtures.base(ofcBase()),
            List.of(Fixtures.base(mirror1.base("mirror1.test"))),
            List.of(),
            Duration.ofMillis(300),
            4,
            Duration.ofMinutes(1),
            1024);
    ResolveResult.Completed result = completed(resolver(fast).resolve(ORG, List.of(), pinned()));
    assertThat(entry(result, 0).asked()).containsExactly(asked("ofc", unavailable("timeout")));
    assertThat(entry(result, 0).outcome()).isEqualTo(resolved("mirror-1"));
  }

  // AC-13: a mirror's 410 is not-found
  @Test
  void aMirrorsGoneIsNotFound() {
    mirror1.answer(
        "/artifacts/sha256/" + hex(profile),
        Reply.status(410, "{\"deletedAt\":\"2026-11-01T10:00:00Z\",\"reason\":\"legal\"}"));
    ResolveResult.Completed result =
        completed(
            resolver(settings(null, List.of(mirror1.base("mirror1.test")), List.of()))
                .resolve(ORG, List.of(), pinned()));
    assertThat(entry(result, 0).asked()).containsExactly(asked("mirror-1", notFound()));
  }

  // AC-14, EC-8: the id without its fragment, query kept, after the mirrors
  @Test
  void anIdUnderAPrefixIsFetchedWithoutItsFragment() {
    ArtifactRef withFragment = ref(idBase() + "reports/r.jwt?v=1#x", report);
    ids.answer("/reports/r.jwt?v=1", Reply.ok(report));
    ResolveResult.Completed result =
        completed(resolver(all()).resolve(ORG, List.of(profile), pinned(withFragment)));
    assertThat(ids.requests).containsExactly("/reports/r.jwt?v=1");
    assertThat(entry(result, 2).asked())
        .extracting(AskedSource::source)
        .containsExactly("supplied", "ofc", "mirror-1", "mirror-2");
    assertThat(entry(result, 2).outcome()).isEqualTo(resolved("id-location"));
  }

  // AC-15: an id outside every prefix is never contacted
  @Test
  void anIdOutsideEveryPrefixIsNeverContacted() {
    String evil = "http://ids.test.evil:" + ids.port() + "/reports/r.jwt";
    ResolveResult.Completed result =
        completed(
            resolver(settings(null, List.of(), List.of(idBase())))
                .resolve(ORG, List.of(profile), pinned(ref(evil, report))));
    assertThat(ids.requests).isEmpty();
    assertThat(entry(result, 2).asked()).containsExactly(asked("supplied", notFound()));
  }

  // AC-16: other bytes and too-large fall through to the next source
  @Test
  void wrongAndOversizedBytesFallThrough() {
    ofc.answer("/ofc/artifacts/sha256/" + hex(profile), Reply.ok(bytes("not the profile")));
    mirror1.answer(
        "/artifacts/sha256/" + hex(profile), Reply.ok(new byte[Resolver.MAX_ARTIFACT_BYTES + 1]));
    mirror2.artifact("/", profile);
    ResolveResult.Completed result = completed(resolver(all()).resolve(ORG, List.of(), pinned()));
    assertThat(entry(result, 0).asked())
        .containsExactly(
            asked("ofc", new Answer.OtherBytes()), asked("mirror-1", new Answer.TooLarge()));
    assertThat(entry(result, 0).outcome()).isEqualTo(resolved("mirror-2"));
  }

  // AC-20: the record names sources and holds no address
  @Test
  void theRecordHoldsNoAddresses() {
    ofc.answer("/ofc/artifacts/sha256/" + hex(profile), Reply.status(500));
    ResolveResult.Completed result =
        completed(resolver(all()).resolve(ORG, List.of(), pinned(reportRef())));
    String record =
        result.record().entries().stream()
            .flatMap(e -> e.asked().stream())
            .map(Object::toString)
            .reduce("", String::concat);
    assertThat(record).contains("ofc", "mirror-1", "mirror-2", "id-location");
    assertThat(record).doesNotContain("ofc.test", "mirror1.test", "ids.test", "http", "/");
  }

  // EC-1: the same artifact pinned twice is fetched once
  @Test
  void theSameReportPinnedTwiceIsFetchedOnce() {
    ofc.artifact("/ofc/", report);
    ResolveResult.Completed result =
        completed(
            resolver(settings(ofcBase(), List.of(), List.of()))
                .resolve(ORG, List.of(profile), pinned(reportRef(), reportRef())));
    assertThat(ofc.requests).containsExactly("/ofc/artifacts/sha256/" + hex(report));
    assertThat(entry(result, 2)).isEqualTo(entry(result, 3));
    assertThat(result.record().entries()).hasSize(4);
  }

  // AC-22: at most 16 fetches per evaluation
  @Test
  void atMost16FetchesRunForOneEvaluation() {
    ofc.delayEverything(30);
    List<ArtifactRef> reports = new ArrayList<>();
    for (int i = 0; i < 64; i++) {
      byte[] b = bytes("report " + i);
      ofc.artifact("/ofc/", b);
      reports.add(ref("https://cat.test/r" + i, b));
    }
    completed(
        resolver(settings(ofcBase(), List.of(), List.of()))
            .resolve(
                ORG, List.of(profile), new PinnedArtifacts(profileRef(), policyRef(), reports)));
    assertThat(ofc.maxInFlight())
        .isLessThanOrEqualTo(Resolver.FETCHES_PER_EVALUATION)
        .isGreaterThan(1);
  }

  // AC-22: at most OVA_FETCH_PARALLELISM fetches on one instance
  @Test
  void atMostTheInstanceParallelismRunsAcrossEvaluations() throws Exception {
    ofc.delayEverything(30);
    ResolverSettings three =
        new ResolverSettings(
            Fixtures.base(ofcBase()),
            List.of(),
            List.of(),
            Duration.ofSeconds(10),
            3,
            Duration.ofMinutes(1),
            1024);
    Resolver resolver = resolver(three);
    List<CompletableFuture<ResolveResult>> runs = new ArrayList<>();
    for (int run = 0; run < 4; run++) {
      List<ArtifactRef> reports = new ArrayList<>();
      for (int i = 0; i < 8; i++) {
        byte[] b = bytes("report " + run + " " + i);
        ofc.artifact("/ofc/", b);
        reports.add(ref("https://cat.test/r" + run + "-" + i, b));
      }
      PinnedArtifacts p = new PinnedArtifacts(profileRef(), policyRef(), reports);
      runs.add(CompletableFuture.supplyAsync(() -> resolver.resolve(ORG, List.of(profile), p)));
    }
    for (CompletableFuture<ResolveResult> run : runs) {
      completed(run.get(30, TimeUnit.SECONDS));
    }
    assertThat(ofc.maxInFlight()).isLessThanOrEqualTo(3);
  }

  // AC-23: over the total, no partial set
  @Test
  void overTheTotalTheResolutionEndsWithResourceLimit() {
    Resolver resolver =
        new Resolver(ResolverSettings.offline(), RULES, LOOPBACK, store, Clock.systemUTC(), 20);
    ResolveResult result =
        resolver.resolve(ORG, List.of(profile, report), pinned(ref("https://cat.test/r", report)));
    assertThat(result).isEqualTo(new ResolveResult.ResourceLimit(ResolveResult.Limit.TOTAL_BYTES));
  }

  // AC-23: the default total is off-core's 256 MiB
  @Test
  void theDefaultTotalIsOffCoresLimit() {
    assertThat(Resolver.MAX_TOTAL_BYTES)
        .isEqualTo(
            org.openfitnessframework.off.core.eval.EvaluationLimits
                .DEFAULT_MAX_TOTAL_RESOLVED_BYTES);
    assertThat(Resolver.MAX_ARTIFACT_BYTES)
        .isEqualTo(
            org.openfitnessframework.off.core.eval.EvaluationLimits.DEFAULT_MAX_ARTIFACT_BYTES);
  }

  // AC-24, EC-7: past the deadline the fetches are cancelled and nothing is handed on
  @Test
  void pastTheDeadlineTheResolutionEndsWithResourceLimit() throws Exception {
    ofc.answer("/ofc/artifacts/sha256/" + hex(profile), Reply.ok(profile).delayed(5000));
    Fixtures.MutableClock clock = new Fixtures.MutableClock(Instant.parse("2026-12-09T10:00:00Z"));
    Resolver resolver =
        new Resolver(settings(ofcBase(), List.of(), List.of()), RULES, LOOPBACK, store, clock);
    CompletableFuture<ResolveResult> run =
        CompletableFuture.supplyAsync(() -> resolver.resolve(ORG, List.of(), pinned()));
    long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (ofc.requests.isEmpty() && System.nanoTime() < until) {
      Thread.onSpinWait();
    }
    clock.advance(Duration.ofMinutes(2));
    long start = System.nanoTime();
    assertThat(run.get(4, TimeUnit.SECONDS))
        .isEqualTo(new ResolveResult.ResourceLimit(ResolveResult.Limit.DEADLINE));
    assertThat(System.nanoTime() - start).isLessThan(TimeUnit.SECONDS.toNanos(3));
  }

  // AC-25: 1,000 reports of 10 KiB at 50 ms each in under 10 s
  @Test
  void aThousandReportsResolveInUnderTenSeconds() {
    ofc.delayEverything(50);
    List<ArtifactRef> reports = new ArrayList<>();
    for (int i = 0; i < 1000; i++) {
      byte[] b = new byte[10 * 1024];
      byte[] label = bytes("report " + i);
      System.arraycopy(label, 0, b, 0, label.length);
      ofc.artifact("/ofc/", b);
      reports.add(ref("https://cat.test/r" + i, b));
    }
    long start = System.nanoTime();
    ResolveResult.Completed result =
        completed(
            resolver(settings(ofcBase(), List.of(), List.of()))
                .resolve(
                    ORG,
                    List.of(profile),
                    new PinnedArtifacts(profileRef(), policyRef(), reports)));
    assertThat(System.nanoTime() - start).isLessThan(TimeUnit.SECONDS.toNanos(10));
    assertThat(result.record().entries()).allMatch(e -> e.outcome() instanceof Outcome.Resolved);
  }

  // AC-26, EC-9: a cached artifact serves another organisation without asking any source
  @Test
  void aCachedArtifactIsReusedForAnyOrganisation() {
    ofc.artifact("/ofc/", profile);
    Resolver resolver = resolver(all());
    completed(resolver.resolve(ORG, List.of(), pinned()));
    int before = ofc.requests.size();
    ResolveResult.Completed again = completed(resolver.resolve("org-b", List.of(), pinned()));
    assertThat(ofc.requests).hasSize(before);
    assertThat(entry(again, 0).outcome()).isEqualTo(new Outcome.Resolved("ofc", true));
    assertThat(entry(again, 0).asked()).isEmpty();
  }

  // AC-27: negative answers and artifacts over 4 MiB are not cached
  @Test
  void negativeAnswersAndLargeArtifactsAreNotCached() {
    byte[] large = new byte[ArtifactCache.MAX_ENTRY_BYTES + 1];
    ArtifactRef largeRef = ref("https://cat.test/large", large);
    ofc.artifact("/ofc/", large);
    Resolver resolver = resolver(settings(ofcBase(), List.of(), List.of()));
    ResolveResult.Completed first = completed(resolver.resolve(ORG, List.of(), pinned(largeRef)));
    assertThat(entry(first, 0).outcome()).isEqualTo(new Outcome.Missing());
    ofc.artifact("/ofc/", profile);
    ResolveResult.Completed second = completed(resolver.resolve(ORG, List.of(), pinned(largeRef)));
    assertThat(entry(second, 0).outcome()).isEqualTo(resolved("ofc"));
    assertThat(entry(second, 2).outcome()).isEqualTo(resolved("ofc"));
    assertThat(ofc.requests).filteredOn(r -> r.endsWith(hex(large))).hasSize(2);
    assertThat(ofc.requests).filteredOn(r -> r.endsWith(hex(profile))).hasSize(2);
  }

  // AC-29: supplied files and store policies never enter the cache
  @Test
  void suppliedFilesNeverEnterTheCache() {
    ofc.artifact("/ofc/", profile);
    Resolver resolver = resolver(settings(ofcBase(), List.of(), List.of()));
    completed(resolver.resolve(ORG, List.of(profile), pinned()));
    ResolveResult.Completed again = completed(resolver.resolve(ORG, List.of(), pinned()));
    assertThat(entry(again, 0).outcome()).isEqualTo(resolved("ofc"));
    assertThat(ofc.requests).containsExactly("/ofc/artifacts/sha256/" + hex(profile));
  }

  // AC-30: off-core reads only the verified bytes, through a resolver without network
  @Test
  void offCoreReadsTheVerifiedBytes() {
    ResolveResult.Completed result =
        completed(resolver(ResolverSettings.offline()).resolve(ORG, List.of(profile), pinned()));
    VerifiedResolution verified = VerifiedResolution.of(result.artifacts().resolver());
    assertThat(verified.resolve(profileRef()).isVerified()).isTrue();
    assertThat(verified.resolve(policyRef()).isVerified()).isTrue();
    assertThat(verified.resolve(reportRef()).isVerified()).isFalse();
  }

  // the store's failure is not hidden as a missing policy
  @Test
  void aFailingPolicySourceFailsTheResolution() {
    Resolver resolver =
        new Resolver(
            ResolverSettings.offline(),
            RULES,
            LOOPBACK,
            (organisation, ref) -> {
              throw new IllegalStateException("store down");
            },
            Clock.systemUTC());
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> resolver.resolve(ORG, List.of(), pinned()))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("store down");
  }

  // an interrupted caller ends the resolution and keeps the interrupt
  @Test
  void anInterruptedCallerGetsResourceLimit() throws Exception {
    ofc.delayEverything(2000);
    Resolver resolver = resolver(settings(ofcBase(), List.of(), List.of()));
    AtomicInteger interrupted = new AtomicInteger();
    CompletableFuture<@Nullable ResolveResult> result = new CompletableFuture<>();
    Thread thread =
        Thread.ofVirtual()
            .start(() -> {
              result.complete(resolver.resolve(ORG, List.of(), pinned()));
              if (Thread.currentThread().isInterrupted()) {
                interrupted.incrementAndGet();
              }
            });
    long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (ofc.requests.isEmpty() && System.nanoTime() < until) {
      Thread.onSpinWait();
    }
    thread.interrupt();
    assertThat(result.get(5, TimeUnit.SECONDS))
        .isEqualTo(new ResolveResult.ResourceLimit(ResolveResult.Limit.DEADLINE));
    thread.join();
    assertThat(interrupted.get()).isEqualTo(1);
  }
}
