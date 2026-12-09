package org.openfitnessframework.off.evaluator.evaluate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class ByteBudgetTest {

  private static void run(ThrowingRunnable action) {
    try {
      action.run();
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }

  @FunctionalInterface
  interface ThrowingRunnable {
    void run() throws InterruptedException;
  }

  @Test
  void takesAndGivesWithinTheCapacity() throws Exception {
    ByteBudget budget = new ByteBudget(100, Duration.ofSeconds(1));
    try (ByteBudget.Lease lease = budget.open()) {
      lease.take(60);
      lease.take(40);
      assertThat(budget.used()).isEqualTo(100);
      assertThat(lease.held()).isEqualTo(100);
      lease.give(30);
      lease.give(-5);
      assertThat(budget.used()).isEqualTo(70);
      lease.give(1000);
      assertThat(lease.held()).isZero();
    }
    assertThat(budget.used()).isZero();
    assertThat(budget.capacity()).isEqualTo(100);
    assertThat(budget.maxWait()).isEqualTo(Duration.ofSeconds(1));
  }

  @Test
  void refusesBadArguments() {
    assertThatThrownBy(() -> new ByteBudget(0, Duration.ofSeconds(1)))
        .isInstanceOf(IllegalArgumentException.class);
    ByteBudget budget = new ByteBudget(10, Duration.ofSeconds(1));
    try (ByteBudget.Lease lease = budget.open()) {
      assertThatThrownBy(() -> lease.take(-1)).isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void closingGivesEverythingBackAndEndsTheLease() throws Exception {
    ByteBudget budget = new ByteBudget(100, Duration.ofSeconds(1));
    ByteBudget.Lease lease = budget.open();
    lease.take(50);
    lease.close();
    lease.close();
    lease.give(10);
    assertThat(budget.used()).isZero();
    assertThatThrownBy(() -> lease.take(1)).isInstanceOf(EvaluationCapacityException.class);
  }

  @Test
  void waitsUntilBytesAreGivenBack() throws Exception {
    ByteBudget budget = new ByteBudget(100, Duration.ofSeconds(10));
    ByteBudget.Lease first = budget.open();
    first.take(80);
    try (ByteBudget.Lease second = budget.open()) {
      CompletableFuture<Void> waiting =
          CompletableFuture.runAsync(() -> run(() -> second.take(50)));
      Thread.sleep(100);
      assertThat(waiting).isNotDone();
      first.close();
      waiting.get(5, TimeUnit.SECONDS);
      assertThat(second.held()).isEqualTo(50);
    }
  }

  @Test
  void waitEndsAfterTheMaximumTime() throws Exception {
    ByteBudget budget = new ByteBudget(100, Duration.ofMillis(200));
    try (ByteBudget.Lease first = budget.open();
        ByteBudget.Lease second = budget.open()) {
      first.take(80);
      // first is busy elsewhere (not waiting), so second simply waits and times out
      long start = System.nanoTime();
      assertThatThrownBy(() -> second.take(50)).isInstanceOf(EvaluationCapacityException.class);
      assertThat(System.nanoTime() - start).isGreaterThanOrEqualTo(150_000_000L);
      assertThat(second.held()).isZero();
      assertThat(budget.used()).isEqualTo(80);
    }
  }

  @Test
  void servesWaitersInOrderOfArrival() throws Exception {
    ByteBudget budget = new ByteBudget(100, Duration.ofSeconds(10));
    ByteBudget.Lease holder = budget.open();
    holder.take(100);
    ByteBudget.Lease older = budget.open();
    ByteBudget.Lease younger = budget.open();
    List<String> order = new CopyOnWriteArrayList<>();
    CompletableFuture<Void> a =
        CompletableFuture.runAsync(() ->
            run(() -> {
              older.take(60);
              order.add("older");
            }));
    Thread.sleep(100);
    CompletableFuture<Void> b =
        CompletableFuture.runAsync(() ->
            run(() -> {
              younger.take(10);
              order.add("younger");
            }));
    Thread.sleep(100);
    // younger would fit after a partial give, but older came first
    holder.give(20);
    Thread.sleep(100);
    assertThat(order).isEmpty();
    // room for older only: younger must still wait behind it
    holder.give(40);
    a.get(5, TimeUnit.SECONDS);
    Thread.sleep(100);
    assertThat(order).containsExactly("older");
    holder.close();
    b.get(5, TimeUnit.SECONDS);
    assertThat(order).containsExactly("older", "younger");
    older.close();
    younger.close();
  }

  @Test
  void theYoungestOfStuckEvaluationsFailsAtOnce() throws Exception {
    ByteBudget budget = new ByteBudget(100, Duration.ofSeconds(30));
    ByteBudget.Lease older = budget.open();
    ByteBudget.Lease younger = budget.open();
    older.take(50);
    younger.take(50);
    CompletableFuture<Void> olderWaits =
        CompletableFuture.runAsync(() -> run(() -> older.take(30)));
    Thread.sleep(100);
    long start = System.nanoTime();
    // both now hold bytes and wait: younger fails at once, older goes on
    assertThatThrownBy(() -> younger.take(30)).isInstanceOf(EvaluationCapacityException.class);
    assertThat(System.nanoTime() - start).isLessThan(5_000_000_000L);
    younger.close();
    olderWaits.get(5, TimeUnit.SECONDS);
    assertThat(older.held()).isEqualTo(80);
    assertThatThrownBy(() -> younger.take(1)).isInstanceOf(EvaluationCapacityException.class);
    older.close();
  }

  @Test
  void aLoneEvaluationThatCannotFitFails() throws Exception {
    ByteBudget budget = new ByteBudget(100, Duration.ofSeconds(30));
    try (ByteBudget.Lease lease = budget.open()) {
      lease.take(90);
      assertThatThrownBy(() -> lease.take(20)).isInstanceOf(EvaluationCapacityException.class);
    }
  }

  @Test
  void interruptedWhileWaiting() throws Exception {
    ByteBudget budget = new ByteBudget(100, Duration.ofSeconds(30));
    try (ByteBudget.Lease holder = budget.open();
        ByteBudget.Lease waiter = budget.open()) {
      holder.take(100);
      CompletableFuture<Throwable> failure = new CompletableFuture<>();
      Thread thread =
          Thread.ofVirtual()
              .start(() -> {
                try {
                  waiter.take(10);
                  failure.complete(null);
                } catch (InterruptedException | RuntimeException e) {
                  failure.complete(e);
                }
              });
      Thread.sleep(100);
      thread.interrupt();
      assertThat(failure.get(5, TimeUnit.SECONDS)).isInstanceOf(InterruptedException.class);
    } catch (ExecutionException e) {
      throw e;
    }
  }
}
