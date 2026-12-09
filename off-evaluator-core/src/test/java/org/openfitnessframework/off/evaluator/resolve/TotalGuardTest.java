package org.openfitnessframework.off.evaluator.resolve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** PROJ-7, AC-47: the guard ends a resolution over its total before it takes from the budget. */
class TotalGuardTest {

  @Test
  void takesWithinTheLimitAndRefusesBeyondWithoutTaking() throws InterruptedException {
    ResolverAllowanceTest.Counting budget = new ResolverAllowanceTest.Counting();
    TotalGuard guard = new TotalGuard(budget, 100);

    guard.take(60);
    guard.take(40);
    assertThatThrownBy(() -> guard.take(1)).isInstanceOf(TotalGuard.Exceeded.class);

    assertThat(budget.held).hasValue(100);
    assertThat(guard.held()).isEqualTo(100);
    guard.give(50);
    assertThat(budget.held).hasValue(50);
    assertThat(guard.held()).isEqualTo(50);
  }

  @Test
  void suppliedBytesCountButAreNotTaken() throws InterruptedException {
    ResolverAllowanceTest.Counting budget = new ResolverAllowanceTest.Counting();
    TotalGuard guard = new TotalGuard(budget, 100);

    guard.held(90);
    assertThatThrownBy(() -> guard.take(11)).isInstanceOf(TotalGuard.Exceeded.class);
    assertThatThrownBy(() -> guard.held(11)).isInstanceOf(TotalGuard.Exceeded.class);

    assertThat(budget.held).hasValue(0);
    assertThat(guard.held()).isEqualTo(90);
  }

  @Test
  void aRefusalOfTheBudgetIsNotCounted() {
    ResolverAllowanceTest.Counting budget = new ResolverAllowanceTest.Counting();
    budget.refuse = true;
    TotalGuard guard = new TotalGuard(budget, 100);

    assertThatThrownBy(() -> guard.take(10)).hasMessage("no room");

    assertThat(guard.held()).isZero();
  }
}
