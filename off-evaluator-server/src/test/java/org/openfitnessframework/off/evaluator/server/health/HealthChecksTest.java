package org.openfitnessframework.off.evaluator.server.health;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** PROJ-3 AC-5, AC-9, EC-3: running the components. */
class HealthChecksTest {

  /** A component with a scripted outcome that counts its checks. */
  static final class Scripted implements HealthComponent {
    private final String name;
    private final boolean critical;
    private final Supplier<Outcome> outcome;
    final AtomicInteger checks = new AtomicInteger();
    final AtomicInteger running = new AtomicInteger();
    final AtomicInteger mostAtOnce = new AtomicInteger();

    Scripted(String name, boolean critical, Supplier<Outcome> outcome) {
      this.name = name;
      this.critical = critical;
      this.outcome = outcome;
    }

    @Override
    public String name() {
      return name;
    }

    @Override
    public boolean critical() {
      return critical;
    }

    @Override
    public Outcome check() {
      checks.incrementAndGet();
      mostAtOnce.accumulateAndGet(running.incrementAndGet(), Math::max);
      try {
        return outcome.get();
      } finally {
        running.decrementAndGet();
      }
    }
  }

  private static Supplier<Outcome> sleeping(Duration duration, Outcome outcome) {
    return () -> {
      try {
        Thread.sleep(duration);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      return outcome;
    };
  }

  private static HealthChecks checks(List<HealthComponent> components) {
    return new HealthChecks(components, Duration.ofMillis(300), Duration.ZERO, System::nanoTime);
  }

  @Test
  void allUpIsUp() {
    try (HealthChecks checks =
        checks(
            List.of(
                new Scripted("db", true, () -> Outcome.UP),
                new Scripted("ofc", false, () -> Outcome.UP)))) {
      HealthReport report = checks.report();
      assertThat(report.status()).isEqualTo(HealthReport.Status.UP);
      assertThat(report.components())
          .extracting(ComponentReport::name)
          .containsExactly("db", "ofc");
      assertThat(report.components()).allSatisfy(c -> assertThat(c.error()).isNull());
      assertThat(checks.ready()).isTrue();
    }
  }

  @Test
  void aNonCriticalComponentDownIsDegradedAndStillReady() {
    try (HealthChecks checks =
        checks(
            List.of(
                new Scripted("db", true, () -> Outcome.UP),
                new Scripted("gateway-jwks", false, () -> Outcome.down("no current copy"))))) {
      HealthReport report = checks.report();
      assertThat(report.status()).isEqualTo(HealthReport.Status.DEGRADED);
      assertThat(report.components().get(1))
          .isEqualTo(new ComponentReport("gateway-jwks", false, false, 0, "no current copy"));
      assertThat(checks.ready()).isTrue();
    }
  }

  @Test
  void aCriticalComponentDownIsDownAndNotReady() {
    try (HealthChecks checks =
        checks(
            List.of(
                new Scripted("db", true, () -> Outcome.down("connection failed")),
                new Scripted("ofc", false, () -> Outcome.down("connect failed"))))) {
      assertThat(checks.report().status()).isEqualTo(HealthReport.Status.DOWN);
      assertThat(checks.ready()).isFalse();
    }
  }

  @Test
  void readyAsksOnlyCriticalComponents() {
    Scripted ofc = new Scripted("ofc", false, () -> Outcome.down("connect failed"));
    try (HealthChecks checks = checks(List.of(new Scripted("db", true, () -> Outcome.UP), ofc))) {
      assertThat(checks.ready()).isTrue();
      assertThat(ofc.checks).hasValue(0);
    }
  }

  @Test
  void aThrowingCheckIsDownWithoutItsMessage() {
    try (HealthChecks checks =
        checks(
            List.of(
                new Scripted(
                    "db",
                    true,
                    () -> {
                      throw new IllegalStateException("password=secret");
                    })))) {
      ComponentReport db = checks.report().components().getFirst();
      assertThat(db.up()).isFalse();
      assertThat(db.error()).isEqualTo("check failed");
    }
  }

  @Test
  void aCheckThatDoesNotAnswerIsDownWithTimeoutWithinTheLimit() {
    Scripted hanging = new Scripted("ofc", false, sleeping(Duration.ofSeconds(30), Outcome.UP));
    try (HealthChecks checks =
        checks(List.of(new Scripted("db", true, () -> Outcome.UP), hanging))) {
      long start = System.nanoTime();
      HealthReport report = checks.report();
      Duration took = Duration.ofNanos(System.nanoTime() - start);

      assertThat(report.status()).isEqualTo(HealthReport.Status.DEGRADED);
      assertThat(report.components().get(1).error()).isEqualTo(Outcome.TIMEOUT);
      assertThat(took).isLessThan(Duration.ofSeconds(2));
    }
  }

  @Test
  void theStandardLimitsFitTheSpec() {
    // AC-9: down after at most 3 seconds; the endpoint answers within 5
    assertThat(HealthChecks.CHECK_LIMIT).isLessThanOrEqualTo(Duration.ofSeconds(3));
    assertThat(HealthChecks.REUSE).isLessThan(Duration.ofSeconds(5));
  }

  @Test
  void componentsAreCheckedSideBySide() {
    List<HealthComponent> slow = new ArrayList<>();
    for (String name : List.of("db", "gateway-jwks", "ofc")) {
      slow.add(new Scripted(name, false, sleeping(Duration.ofMillis(200), Outcome.UP)));
    }
    try (HealthChecks checks =
        new HealthChecks(slow, Duration.ofSeconds(3), Duration.ZERO, System::nanoTime)) {
      long start = System.nanoTime();
      assertThat(checks.report().status()).isEqualTo(HealthReport.Status.UP);
      assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(550));
    }
  }

  @Test
  void concurrentRequestsShareOneCheckPerComponent() throws Exception {
    CountDownLatch release = new CountDownLatch(1);
    Scripted db =
        new Scripted(
            "db",
            true,
            () -> {
              try {
                release.await(5, TimeUnit.SECONDS);
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
              return Outcome.UP;
            });
    try (HealthChecks checks =
        new HealthChecks(List.of(db), Duration.ofSeconds(3), Duration.ZERO, System::nanoTime)) {
      List<CompletableFuture<HealthReport>> requests = new ArrayList<>();
      for (int i = 0; i < 50; i++) {
        requests.add(CompletableFuture.supplyAsync(checks::report));
      }
      Thread.sleep(200);
      release.countDown();
      for (CompletableFuture<HealthReport> request : requests) {
        assertThat(request.get(5, TimeUnit.SECONDS).status()).isEqualTo(HealthReport.Status.UP);
      }
      assertThat(db.mostAtOnce).hasValue(1);
      assertThat(db.checks.get()).isLessThan(50);
    }
  }

  @Test
  void aResultIsReusedForTheReuseTime() {
    AtomicLong now = new AtomicLong();
    Scripted db = new Scripted("db", true, () -> Outcome.UP);
    try (HealthChecks checks =
        new HealthChecks(List.of(db), Duration.ofSeconds(3), Duration.ofSeconds(2), now::get)) {
      checks.report();
      now.addAndGet(Duration.ofMillis(1_999).toNanos());
      checks.report();
      checks.ready();
      assertThat(db.checks).hasValue(1);
      now.addAndGet(Duration.ofMillis(1).toNanos());
      checks.report();
      assertThat(db.checks).hasValue(2);
    }
  }

  @Test
  void aHangingCheckIsNotJoinedByASecondOne() throws Exception {
    CountDownLatch release = new CountDownLatch(1);
    Scripted db =
        new Scripted(
            "db",
            true,
            () -> {
              // ignores interrupts, like a blocked socket read
              boolean released = false;
              while (!released) {
                try {
                  released = release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                  // keep hanging
                }
              }
              return Outcome.UP;
            });
    try (HealthChecks checks =
        new HealthChecks(List.of(db), Duration.ofMillis(100), Duration.ZERO, System::nanoTime)) {
      assertThat(checks.report().components().getFirst().error()).isEqualTo(Outcome.TIMEOUT);
      assertThat(checks.report().components().getFirst().error()).isEqualTo(Outcome.TIMEOUT);
      assertThat(db.checks).hasValue(1);
      release.countDown();
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (db.running.get() > 0 && System.nanoTime() < deadline) {
        Thread.sleep(10);
      }
      Thread.sleep(50);
      assertThat(checks.report().status()).isEqualTo(HealthReport.Status.UP);
      assertThat(db.checks).hasValue(2);
    }
  }

  @Test
  void refusesTwoComponentsWithOneName() {
    org.assertj.core.api.Assertions.assertThatThrownBy(() ->
            new HealthChecks(
                List.of(
                    new Scripted("db", true, () -> Outcome.UP),
                    new Scripted("db", true, () -> Outcome.UP))))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void anOutcomeIsEitherUpOrDownWithAnError() {
    assertThat(Outcome.UP.error()).isNull();
    assertThat(Outcome.down("timeout").up()).isFalse();
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> new Outcome(true, "x"))
        .isInstanceOf(IllegalArgumentException.class);
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> new Outcome(false, null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void afterCloseChecksAreDown() {
    HealthChecks checks = checks(List.of(new Scripted("db", true, () -> Outcome.UP)));
    checks.close();
    assertThat(checks.ready()).isFalse();
  }

  @Test
  void gatewayJwksFollowsTheCache() {
    AtomicInteger usable = new AtomicInteger(1);
    GatewayJwksComponent component = new GatewayJwksComponent(() -> usable.get() == 1);
    assertThat(component.name()).isEqualTo("gateway-jwks");
    assertThat(component.critical()).isFalse();
    assertThat(component.check()).isEqualTo(Outcome.UP);
    usable.set(0);
    assertThat(component.check()).isEqualTo(Outcome.down("no current copy"));
  }
}
