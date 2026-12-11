package org.openfitnessframework.off.evaluator.policy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.evaluator.fetch.Allowance;
import org.openfitnessframework.off.evaluator.fetch.FetchFailure;
import org.openfitnessframework.off.evaluator.fetch.FetchLocation;
import org.openfitnessframework.off.evaluator.fetch.FetchResult;
import org.openfitnessframework.off.evaluator.fetch.Fetcher;
import org.openfitnessframework.off.evaluator.observe.CoreMetrics;
import org.openfitnessframework.off.evaluator.observe.LogContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The fetches of one draft call (PROJ-8, AC-21 to AC-23): each URL at most once, at most {@link
 * #PARALLEL} at a time, each on a virtual thread through the one fetcher, nothing cached beyond the
 * call. After the call's deadline no fetch starts, and every open one is cancelled and counts as a
 * timeout. Used by one thread; the fetches run on their own threads.
 */
final class DraftFetches implements AutoCloseable {

  /** Most fetches of one call at the same time. */
  static final int PARALLEL = 8;

  /** Log source of a JWKS fetch. */
  static final String JWKS = "jwks";

  /** Log source of a directory fetch. */
  static final String DIRECTORY = "ofc-directory";

  /** The event of a draft's fetch. */
  static final String DRAFT_EVENT = "draft.fetch";

  /** The event of an open-trust key fetch (PROJ-12). */
  static final String OPEN_TRUST_EVENT = "open-trust.fetch";

  private static final Logger LOG = LoggerFactory.getLogger(DraftFetches.class);
  private static final FetchResult TIMEOUT = new FetchResult.Failed(FetchFailure.TIMEOUT);

  private final Fetcher fetcher;
  private final long deadline;
  private final @Nullable String requestId;
  private final CoreMetrics metrics;
  private final String eventName;
  private final Semaphore permits = new Semaphore(PARALLEL, true);
  private final Map<FetchLocation, Pending> pending = new LinkedHashMap<>();

  /** One fetch: its answer once known, and the thread that fetches. */
  private record Pending(
      CompletableFuture<FetchResult> answer,
      Thread thread,
      FetchLocation location,
      String source,
      long start) {}

  /**
   * Creates the fetches of one call.
   *
   * @param fetcher the one fetcher with the draft limits
   * @param deadline the call's deadline, in {@link System#nanoTime()}
   */
  DraftFetches(Fetcher fetcher, long deadline) {
    this(fetcher, deadline, null, CoreMetrics.NONE);
  }

  /**
   * Creates the fetches of one call that send the request id to the OFC's issuer directory, and
   * only there (PROJ-13, AC-9).
   *
   * @param fetcher the one fetcher with the draft limits
   * @param deadline the call's deadline, in {@link System#nanoTime()}
   * @param requestId the request id of the call, {@code null} for none
   * @param metrics receives each fetch's source and result
   */
  DraftFetches(Fetcher fetcher, long deadline, @Nullable String requestId, CoreMetrics metrics) {
    this(fetcher, deadline, requestId, metrics, DRAFT_EVENT);
  }

  /**
   * Creates the fetches of one call that log each fetch as the given event.
   *
   * @param fetcher the one fetcher with the draft limits
   * @param deadline the call's deadline, in {@link System#nanoTime()}
   * @param requestId the request id of the call, {@code null} for none
   * @param metrics receives each fetch's source and result
   * @param event {@link #DRAFT_EVENT} or {@link #OPEN_TRUST_EVENT}
   */
  DraftFetches(
      Fetcher fetcher,
      long deadline,
      @Nullable String requestId,
      CoreMetrics metrics,
      String event) {
    this.fetcher = fetcher;
    this.deadline = deadline;
    this.requestId = requestId;
    this.metrics = metrics;
    this.eventName = event;
  }

  /**
   * Starts fetching a location, unless it was started before in this call.
   *
   * @param location the location
   * @param source {@link #JWKS} or {@link #DIRECTORY}, for the log
   */
  void start(FetchLocation location, String source) {
    if (pending.containsKey(location)) {
      return;
    }
    CompletableFuture<FetchResult> answer = new CompletableFuture<>();
    long start = System.nanoTime();
    Thread thread =
        Thread.ofVirtual()
            .name("ova-draft-fetch")
            .unstarted(LogContext.with(requestId, () -> run(answer, location, source, start)));
    pending.put(location, new Pending(answer, thread, location, source, start));
    if (pastDeadline()) {
      finish(answer, TIMEOUT, location, source, start);
      return;
    }
    thread.start();
  }

  private void run(
      CompletableFuture<FetchResult> answer, FetchLocation location, String source, long start) {
    try {
      permits.acquire();
    } catch (InterruptedException e) {
      finish(answer, TIMEOUT, location, source, start);
      return;
    }
    try {
      if (pastDeadline()) {
        finish(answer, TIMEOUT, location, source, start);
        return;
      }
      String accept =
          source.equals(JWKS) ? "application/jwk-set+json, application/json" : "application/json";
      // AC-9: only the OFC's issuer directory gets the request id, never an issuer's JWKS URL
      String id = source.equals(DIRECTORY) ? requestId : null;
      finish(answer, fetcher.get(location, accept, Allowance.NONE, id), location, source, start);
    } catch (RuntimeException e) {
      finish(answer, new FetchResult.Failed(FetchFailure.CONNECT_FAILED), location, source, start);
    } finally {
      permits.release();
    }
  }

  /**
   * Waits for the answer of a started location, at most until the call's deadline.
   *
   * @param location the location
   * @return the answer; a timeout if the deadline passed first
   * @throws InterruptedException if the calling thread is interrupted
   */
  FetchResult result(FetchLocation location) throws InterruptedException {
    Pending p = pending.get(location);
    if (p == null) {
      throw new IllegalStateException("not started");
    }
    long remaining = deadline - System.nanoTime();
    try {
      return p.answer().get(Math.max(0, remaining), TimeUnit.NANOSECONDS);
    } catch (TimeoutException e) {
      finish(p.answer(), TIMEOUT, p.location(), p.source(), p.start());
      p.thread().interrupt();
      return p.answer().join();
    } catch (ExecutionException e) {
      throw new IllegalStateException("a fetch failed unexpectedly", e);
    }
  }

  /**
   * The number of distinct locations fetched or asked for in this call.
   *
   * @return the count
   */
  int count() {
    return pending.size();
  }

  /** Cancels every fetch still open; their answers count as timeouts. */
  @Override
  public void close() {
    List<Pending> open = new ArrayList<>(pending.values());
    for (Pending p : open) {
      if (!p.answer().isDone()) {
        finish(p.answer(), TIMEOUT, p.location(), p.source(), p.start());
        p.thread().interrupt();
      }
    }
  }

  private boolean pastDeadline() {
    return System.nanoTime() - deadline >= 0;
  }

  /** Completes an answer once; whoever completes it writes the one log line of the fetch. */
  private void finish(
      CompletableFuture<FetchResult> answer,
      FetchResult result,
      FetchLocation location,
      String source,
      long start) {
    if (answer.complete(result)) {
      String outcome = outcome(result);
      metrics.draftFetch(source, outcome);
      // the event names stay literal here, so the event catalogue test finds them
      var event =
          (eventName.equals(OPEN_TRUST_EVENT)
                  ? LOG.atInfo().setMessage("open-trust.fetch")
                  : LOG.atInfo().setMessage("draft.fetch"))
              .addKeyValue("source", source)
              .addKeyValue("scheme", location.scheme())
              .addKeyValue("host", location.host())
              .addKeyValue("path", location.path())
              .addKeyValue("answer", outcome);
      int status = status(result);
      if (status != 0) {
        event = event.addKeyValue("status", status);
      }
      event.addKeyValue("durationMs", (System.nanoTime() - start) / 1_000_000).log();
    }
  }

  /**
   * The fixed outcome of a fetch, for the log and the metrics.
   *
   * @return {@code fetched} (a {@code 200}), {@code status}, {@code too-large}, {@code timeout},
   *     {@code connection} or {@code refused}
   */
  static String outcome(FetchResult result) {
    return switch (result) {
      case FetchResult.Fetched ok -> ok.status() == 200 ? "fetched" : DraftCause.STATUS;
      case FetchResult.Failed failed ->
          failed.failure() == FetchFailure.TOO_LARGE
              ? "too-large"
              : DraftCause.of(failed.failure());
    };
  }

  private static int status(FetchResult result) {
    return switch (result) {
      case FetchResult.Fetched ok -> ok.status();
      case FetchResult.Failed failed -> failed.status();
    };
  }
}
