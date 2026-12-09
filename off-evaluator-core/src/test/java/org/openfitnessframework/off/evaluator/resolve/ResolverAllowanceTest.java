package org.openfitnessframework.off.evaluator.resolve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.openfitnessframework.off.evaluator.resolve.Fixtures.LOOPBACK;
import static org.openfitnessframework.off.evaluator.resolve.Fixtures.RULES;
import static org.openfitnessframework.off.evaluator.resolve.Fixtures.bytes;
import static org.openfitnessframework.off.evaluator.resolve.Fixtures.ref;
import static org.openfitnessframework.off.evaluator.resolve.Fixtures.settings;

import java.io.IOException;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.evaluator.fetch.Allowance;

/** PROJ-7, AC-39: the resolver takes what it holds and gives back what it does not keep. */
class ResolverAllowanceTest {

  private final byte[] profile = bytes("{\"profile\":1}");
  private final byte[] policy = bytes("{\"policy\":1}");
  private final byte[] report = bytes("report-bytes-".repeat(100));
  private final byte[] other = bytes("other-bytes");
  private StubServer ofc;
  private StubServer mirror;

  @BeforeEach
  void start() throws IOException {
    ofc = new StubServer();
    mirror = new StubServer();
  }

  @AfterEach
  void stop() {
    ofc.close();
    mirror.close();
  }

  private Resolver resolver() {
    return new Resolver(
        settings(ofc.base("ofc.test"), List.of(mirror.base("mirror1.test")), List.of()),
        RULES,
        LOOPBACK,
        (organisation, ref) -> Optional.of(policy),
        Clock.systemUTC());
  }

  private PinnedArtifacts pinned(ArtifactRef... reports) {
    return new PinnedArtifacts(
        ref("https://cat.test/profile", profile),
        ref("https://org.test/policy", policy),
        List.of(reports));
  }

  static final class Counting implements Allowance {
    final AtomicLong held = new AtomicLong();
    volatile boolean refuse;

    @Override
    public void take(long bytes) {
      if (refuse) {
        throw new IllegalStateException("no room");
      }
      held.addAndGet(bytes);
    }

    @Override
    public void give(long bytes) {
      held.addAndGet(-bytes);
    }
  }

  @Test
  void holdsExactlyTheResolvedNetworkAndStoreBytes() {
    ofc.artifact("/", profile);
    // the OFC answers other bytes for the report: given back; the mirror has it
    ofc.answer("/artifacts/sha256/" + Fixtures.hex(report), StubServer.Reply.ok(other));
    mirror.artifact("/", report);
    byte[] supplied = bytes("supplied");
    Counting allowance = new Counting();

    ResolveResult result =
        resolver()
            .resolve(
                "org",
                List.of(supplied),
                pinned(ref("https://r.test/a", report), ref("https://cat.test/profile", profile)),
                allowance);

    assertThat(result).isInstanceOf(ResolveResult.Completed.class);
    // the profile pinned twice under the same ref is resolved once and counted once
    assertThat(allowance.held).hasValue(profile.length + policy.length + report.length);
  }

  @Test
  void cacheHitsAreTaken() {
    ofc.artifact("/", profile);
    Resolver resolver = resolver();
    resolver.resolve("org", List.of(), pinned(), new Counting());
    Counting allowance = new Counting();

    ResolveResult.Completed result =
        (ResolveResult.Completed) resolver.resolve("org", List.of(), pinned(), allowance);

    assertThat(result.record().entries().get(0).outcome())
        .isEqualTo(new Outcome.Resolved("ofc", true));
    assertThat(allowance.held).hasValue(profile.length + policy.length);
  }

  @Test
  void aRefusalEndsTheResolution() {
    ofc.artifact("/", profile);
    Counting allowance = new Counting();
    allowance.refuse = true;

    assertThatThrownBy(() -> resolver().resolve("org", List.of(), pinned(), allowance))
        .hasMessage("no room");
  }

  @Test
  void theSameBytesUnderTwoRolesAreGivenBackOnce() {
    // the profile ref is also pinned as a report: two walks, one kept
    ofc.artifact("/", profile);
    Counting allowance = new Counting();
    ArtifactRef same = ref("https://cat.test/profile", profile);

    resolver().resolve("org", List.of(), pinned(same), allowance);

    assertThat(allowance.held).hasValue(profile.length + policy.length);
  }

  // PROJ-7, AC-47: over the total, the resolution ends with RESOURCE_LIMIT and never waits for room
  @Test
  void overTheTotalTheResolutionDoesNotWaitForRoom() {
    byte[] large = new byte[3 * 1024 * 1024];
    java.util.Arrays.fill(large, (byte) 'x');
    ofc.artifact("/", profile);
    ofc.artifact("/", large);
    long total = 1024 * 1024;
    Resolver resolver =
        new Resolver(
            settings(ofc.base("ofc.test"), List.of(), List.of()),
            RULES,
            LOOPBACK,
            (organisation, ref) -> Optional.of(policy),
            Clock.systemUTC(),
            total);
    // an instance budget with room for the total and its slack, then none
    long room = total + Resolver.RESERVE_SLACK + 256 * 1024;
    Allowance budget =
        new Allowance() {
          private final AtomicLong held = new AtomicLong();

          @Override
          public void take(long bytes) throws InterruptedException {
            if (held.addAndGet(bytes) > room) {
              Thread.sleep(60_000);
            }
          }

          @Override
          public void give(long bytes) {
            held.addAndGet(-bytes);
          }
        };

    long start = System.nanoTime();
    ResolveResult result =
        resolver.resolve("org", List.of(), pinned(ref("https://r.test/large", large)), budget);

    assertThat(result).isEqualTo(new ResolveResult.ResourceLimit(ResolveResult.Limit.TOTAL_BYTES));
    assertThat(java.time.Duration.ofNanos(System.nanoTime() - start))
        .isLessThan(java.time.Duration.ofSeconds(20));
  }

  @Test
  void theTotalMustBeWithinOffCoresLimit() {
    for (long total : new long[] {0, Resolver.MAX_TOTAL_BYTES + 1}) {
      assertThatThrownBy(() ->
              new Resolver(
                  settings(null, List.of(), List.of()),
                  RULES,
                  LOOPBACK,
                  null,
                  Clock.systemUTC(),
                  total))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }
}
