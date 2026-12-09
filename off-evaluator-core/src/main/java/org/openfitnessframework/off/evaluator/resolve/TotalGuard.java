package org.openfitnessframework.off.evaluator.resolve;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import org.openfitnessframework.off.evaluator.fetch.Allowance;

/**
 * The bytes one resolution holds, checked against its total before they are taken from the
 * evaluation's allowance (PROJ-7, AC-47). Counted are the bytes each fetch has received so far,
 * cache hits, store policies and matched supplied files. A take that would go past the limit ends
 * the resolution with {@link Exceeded} instead of waiting for room in the instance's budget, so an
 * evaluation above the total gets {@code RESOURCE_LIMIT}, never {@code 503 EVALUATION_CAPACITY}
 * when it is alone. Thread-safe.
 */
final class TotalGuard implements Allowance {

  /** The resolution holds more than its total. */
  static final class Exceeded extends RuntimeException {
    private static final long serialVersionUID = 1L;

    Exceeded() {
      super("the resolved artifacts exceed the total", null, false, false);
    }
  }

  private final Allowance inner;
  private final long limit;
  private final AtomicLong held = new AtomicLong();

  /**
   * Creates the guard.
   *
   * @param inner the evaluation's allowance
   * @param limit most bytes the resolution may hold
   */
  TotalGuard(Allowance inner, long limit) {
    this.inner = Objects.requireNonNull(inner, "inner");
    this.limit = limit;
  }

  @Override
  public void take(long bytes) throws InterruptedException {
    count(bytes);
    boolean taken = false;
    try {
      inner.take(bytes);
      taken = true;
    } finally {
      if (!taken) {
        held.addAndGet(-bytes);
      }
    }
  }

  @Override
  public void give(long bytes) {
    held.addAndGet(-bytes);
    inner.give(bytes);
  }

  /**
   * Counts bytes the resolution holds that the allowance already has, e.g. a matched supplied file.
   *
   * @param bytes how many
   * @throws Exceeded if the resolution now holds more than its limit
   */
  void held(long bytes) {
    count(bytes);
  }

  /**
   * The bytes the resolution holds now.
   *
   * @return bytes
   */
  long held() {
    return held.get();
  }

  private void count(long bytes) {
    long now = held.addAndGet(bytes);
    if (now > limit) {
      held.addAndGet(-bytes);
      throw new Exceeded();
    }
  }
}
