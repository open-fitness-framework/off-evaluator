package org.openfitnessframework.off.evaluator.server.health;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;

/**
 * Runs the configured components (AC-9, EC-3). Each check runs on its own virtual thread and counts
 * as {@code down} with {@code error: "timeout"} after {@link #CHECK_LIMIT}; the components run side
 * by side, so an answer takes at most about that long. Per component at most one check runs at a
 * time: callers that arrive meanwhile share its result, a result is reused for {@link #REUSE}, and
 * while a check that was cut off still hangs, no new one starts.
 */
public final class HealthChecks implements AutoCloseable {

  /** Most time one check may take. */
  public static final Duration CHECK_LIMIT = Duration.ofSeconds(3);

  /** How long a result is shared, counted from the start of its check. */
  public static final Duration REUSE = Duration.ofSeconds(2);

  private final List<Slot> slots;
  private final Duration limit;
  private final long reuseNanos;
  private final LongSupplier nanoTime;
  private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

  /**
   * Creates the checks with the standard limits.
   *
   * @param components the configured components, in the order of {@code checks}
   */
  public HealthChecks(List<HealthComponent> components) {
    this(components, CHECK_LIMIT, REUSE, System::nanoTime);
  }

  HealthChecks(
      List<HealthComponent> components, Duration limit, Duration reuse, LongSupplier nanoTime) {
    this.limit = Objects.requireNonNull(limit, "limit");
    this.reuseNanos = reuse.toNanos();
    this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
    List<Slot> list = new ArrayList<>();
    for (HealthComponent component : components) {
      if (list.stream().anyMatch(s -> s.component.name().equals(component.name()))) {
        throw new IllegalArgumentException("duplicate component " + component.name());
      }
      list.add(new Slot(component));
    }
    this.slots = List.copyOf(list);
  }

  /**
   * Checks every component.
   *
   * @return the state of each, in the configured order
   */
  public HealthReport report() {
    return new HealthReport(run(false));
  }

  /**
   * Checks the critical components only, for {@code /readyz}.
   *
   * @return {@code true} if every critical component is up
   */
  public boolean ready() {
    return run(true).stream().allMatch(ComponentReport::up);
  }

  private List<ComponentReport> run(boolean criticalOnly) {
    List<CompletableFuture<ComponentReport>> pending = new ArrayList<>();
    for (Slot slot : slots) {
      if (!criticalOnly || slot.component.critical()) {
        pending.add(slot.result());
      }
    }
    // every future completes by its limit at the latest
    return pending.stream().map(CompletableFuture::join).toList();
  }

  @Override
  public void close() {
    executor.shutdownNow();
  }

  private final class Slot {
    private final HealthComponent component;
    private @Nullable CompletableFuture<ComponentReport> current;
    private long startedAt;

    /** A check runs, possibly past its limit. */
    private final AtomicBoolean busy = new AtomicBoolean();

    Slot(HealthComponent component) {
      this.component = component;
    }

    synchronized CompletableFuture<ComponentReport> result() {
      long now = nanoTime.getAsLong();
      CompletableFuture<ComponentReport> shared = current;
      if (shared != null && (!shared.isDone() || now - startedAt < reuseNanos)) {
        return shared;
      }
      startedAt = now;
      if (busy.get()) {
        // the last check was cut off and still hangs: never a second one beside it
        current = CompletableFuture.completedFuture(report(Outcome.down(Outcome.TIMEOUT), 0));
        return Objects.requireNonNull(current);
      }
      CompletableFuture<ComponentReport> result = new CompletableFuture<>();
      ComponentReport timedOut = report(Outcome.down(Outcome.TIMEOUT), 0);
      Future<?> started;
      busy.set(true);
      try {
        started =
            executor.submit(() -> {
              long start = nanoTime.getAsLong();
              Outcome outcome;
              try {
                outcome = component.check();
              } catch (RuntimeException e) {
                outcome = Outcome.down("check failed");
              } finally {
                busy.set(false);
              }
              long millis = TimeUnit.NANOSECONDS.toMillis(nanoTime.getAsLong() - start);
              result.complete(report(outcome, millis));
            });
      } catch (RejectedExecutionException e) {
        busy.set(false);
        // stopping
        current = CompletableFuture.completedFuture(report(Outcome.down("check failed"), 0));
        return Objects.requireNonNull(current);
      }
      var unusedTimeout = result.completeOnTimeout(timedOut, limit.toNanos(), TimeUnit.NANOSECONDS);
      var unusedCancel =
          result.thenRun(() -> {
            if (busy.get()) {
              // cut off: interrupts a fetch; JDBC ends by its own time limits
              started.cancel(true);
            }
          });
      current = result;
      return result;
    }

    private ComponentReport report(Outcome outcome, long millis) {
      return new ComponentReport(
          component.name(), component.critical(), outcome.up(), millis, outcome.error());
    }
  }
}
