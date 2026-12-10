package org.openfitnessframework.off.evaluator.evaluate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import org.openfitnessframework.off.evaluator.fetch.Allowance;
import org.openfitnessframework.off.evaluator.observe.CoreMetrics;

/**
 * The bytes all running evaluations of one instance may hold together (AC-39, AC-40). Each
 * evaluation opens a {@link Lease}; its bytes never make the total exceed the capacity. A lease
 * that has to wait is served in order of arrival of the evaluations and waits at most {@link
 * #maxWait()}; then it fails with {@link EvaluationCapacityException}. When every lease that holds
 * bytes is itself waiting, none of them could ever go on: the youngest of them fails at once and
 * gives its bytes back. Thread-safe; uses a lock (not {@code synchronized}), so that waiting
 * virtual threads do not pin their carriers.
 */
public final class ByteBudget {

  /** Default most time one wait lasts: 10 s. */
  public static final Duration DEFAULT_MAX_WAIT = Duration.ofSeconds(10);

  private final long capacity;
  private final Duration maxWait;
  private final CoreMetrics metrics;
  private final ReentrantLock lock = new ReentrantLock();
  private final Condition changed = lock.newCondition();
  private final List<Lease> leases = new ArrayList<>();
  private long used;
  private long arrivals;

  /**
   * Creates the budget.
   *
   * @param capacity most bytes in all, greater than zero
   * @param maxWait most time one wait lasts
   */
  public ByteBudget(long capacity, Duration maxWait) {
    this(capacity, maxWait, CoreMetrics.NONE);
  }

  /**
   * Creates the budget that reports each evaluation's admission when its lease closes (PROJ-13).
   *
   * @param capacity most bytes in all, greater than zero
   * @param maxWait most time one wait lasts
   * @param metrics receives {@code immediate}, {@code waited} or {@code refused} per lease
   */
  public ByteBudget(long capacity, Duration maxWait, CoreMetrics metrics) {
    this.metrics = Objects.requireNonNull(metrics, "metrics");
    if (capacity <= 0) {
      throw new IllegalArgumentException("the capacity must be greater than zero");
    }
    this.capacity = capacity;
    this.maxWait = Objects.requireNonNull(maxWait, "maxWait");
  }

  /**
   * The capacity.
   *
   * @return bytes
   */
  public long capacity() {
    return capacity;
  }

  /**
   * Most time one wait lasts.
   *
   * @return the duration
   */
  public Duration maxWait() {
    return maxWait;
  }

  /**
   * Bytes held by all leases now.
   *
   * @return bytes
   */
  public long used() {
    lock.lock();
    try {
      return used;
    } finally {
      lock.unlock();
    }
  }

  /**
   * Opens a lease for one evaluation; its place in the order of arrival is now.
   *
   * @return the lease, to be closed when the answer is sent
   */
  public Lease open() {
    lock.lock();
    try {
      Lease lease = new Lease(arrivals++);
      leases.add(lease);
      return lease;
    } finally {
      lock.unlock();
    }
  }

  /** The bytes of one evaluation. Thread-safe; several threads may take at once. */
  public final class Lease implements Allowance, AutoCloseable {
    private final long arrival;
    private final List<Long> pending = new ArrayList<>();
    private long held;
    private boolean failed;
    private boolean closed;
    private boolean waited;
    private boolean refused;

    private Lease(long arrival) {
      this.arrival = arrival;
    }

    /**
     * Bytes this lease holds now.
     *
     * @return bytes
     */
    public long held() {
      lock.lock();
      try {
        return held;
      } finally {
        lock.unlock();
      }
    }

    /**
     * {@inheritDoc}
     *
     * @throws EvaluationCapacityException if no room becomes free in time, or the lease failed or
     *     was closed
     */
    @Override
    public void take(long bytes) throws InterruptedException {
      if (bytes < 0) {
        throw new IllegalArgumentException("bytes must be at least 0");
      }
      lock.lock();
      try {
        check();
        if (mayTake(bytes)) {
          grant(bytes);
          return;
        }
        long remaining = maxWait.toNanos();
        waited = true;
        Long request = bytes;
        pending.add(request);
        try {
          while (true) {
            failYoungestIfStuck();
            if (failed) {
              refused = true;
            }
            check();
            if (mayTake(bytes)) {
              grant(bytes);
              return;
            }
            if (remaining <= 0) {
              refused = true;
              throw new EvaluationCapacityException("no room in the byte budget in time");
            }
            remaining = changed.awaitNanos(remaining);
          }
        } finally {
          pending.remove(request);
          // another lease may be next now, or may be stuck without this waiter
          changed.signalAll();
        }
      } finally {
        lock.unlock();
      }
    }

    @Override
    public void give(long bytes) {
      lock.lock();
      try {
        if (closed) {
          return;
        }
        long given = Math.min(Math.max(bytes, 0), held);
        held -= given;
        used -= given;
        changed.signalAll();
      } finally {
        lock.unlock();
      }
    }

    /** Gives every byte back; later takes fail. Reports the lease's admission once. */
    @Override
    public void close() {
      String admission;
      lock.lock();
      try {
        if (closed) {
          return;
        }
        admission =
            refused || failed
                ? CoreMetrics.REFUSED
                : waited ? CoreMetrics.WAITED : CoreMetrics.IMMEDIATE;
        used -= held;
        held = 0;
        closed = true;
        leases.remove(this);
        changed.signalAll();
      } finally {
        lock.unlock();
      }
      metrics.admission(admission);
    }

    private void check() {
      if (closed) {
        throw new EvaluationCapacityException("the evaluation has ended");
      }
      if (failed) {
        throw new EvaluationCapacityException("the byte budget is held by waiting evaluations");
      }
    }

    /** Room, and no older lease is waiting. */
    private boolean mayTake(long bytes) {
      if (used + bytes > capacity) {
        return false;
      }
      for (Lease other : leases) {
        if (other != this && other.arrival < arrival && !other.pending.isEmpty() && !other.failed) {
          return false;
        }
      }
      return true;
    }

    private void grant(long bytes) {
      held += bytes;
      used += bytes;
    }
  }

  /**
   * If every lease that holds bytes is waiting and the oldest waiting lease cannot be served with
   * what is free, no byte will ever be given back: the youngest lease that holds bytes fails.
   */
  private void failYoungestIfStuck() {
    Lease youngest = null;
    Lease oldest = null;
    for (Lease lease : leases) {
      if (lease.failed) {
        if (lease.held > 0) {
          // its evaluation ends and gives the bytes back
          return;
        }
        continue;
      }
      if (lease.held > 0) {
        if (lease.pending.isEmpty()) {
          return;
        }
        if (youngest == null || lease.arrival > youngest.arrival) {
          youngest = lease;
        }
      }
      if (!lease.pending.isEmpty() && (oldest == null || lease.arrival < oldest.arrival)) {
        oldest = lease;
      }
    }
    if (youngest == null || oldest == null) {
      return;
    }
    long smallest = Long.MAX_VALUE;
    for (long bytes : oldest.pending) {
      smallest = Math.min(smallest, bytes);
    }
    if (used + smallest <= capacity) {
      return;
    }
    youngest.failed = true;
    changed.signalAll();
  }
}
