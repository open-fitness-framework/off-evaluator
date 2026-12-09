package org.openfitnessframework.off.evaluator.server.gateway;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.evaluator.fetch.FetchResult;
import org.openfitnessframework.off.evaluator.fetch.Fetcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The cache of the gateway's JWKS (AC-7, AC-8). Fetched in the background at start (the start never
 * waits) and every {@link #REFRESH_INTERVAL}; a token whose {@code kid} is not cached causes one
 * extra fetch, at most one every {@link #UNKNOWN_KID_INTERVAL}, while the request waits. A fetched
 * copy is used while it is younger than the maximum age; a failed fetch keeps the last copy.
 */
public final class GatewayKeys implements AutoCloseable {

  /** Interval of the background fetch. */
  public static final Duration REFRESH_INTERVAL = Duration.ofMinutes(5);

  /** Least time between two extra fetches for an unknown {@code kid}. */
  public static final Duration UNKNOWN_KID_INTERVAL = Duration.ofSeconds(30);

  private static final Logger LOG = LoggerFactory.getLogger(GatewayKeys.class);

  private final URI url;
  private final Duration maxAge;
  private final Fetcher fetcher;
  private final Clock clock;
  private final ReentrantLock demand = new ReentrantLock();
  private volatile @Nullable Snapshot snapshot;
  private @Nullable Instant lastExtraFetch;
  private @Nullable ScheduledExecutorService scheduler;

  /**
   * Creates the cache without fetching.
   *
   * @param url the JWKS URL
   * @param maxAge how long a fetched copy is used
   * @param fetcher the Section 13 fetcher
   * @param clock the clock for ages and the extra fetch interval
   */
  public GatewayKeys(URI url, Duration maxAge, Fetcher fetcher, Clock clock) {
    this.url = Objects.requireNonNull(url, "url");
    this.maxAge = Objects.requireNonNull(maxAge, "maxAge");
    this.fetcher = Objects.requireNonNull(fetcher, "fetcher");
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  /** The outcome of looking up a key. */
  public sealed interface Lookup {}

  /**
   * The key.
   *
   * @param key the key
   */
  public record Found(GatewayKey key) implements Lookup {}

  /** A usable copy is cached, but it has no such key. */
  public record Unknown() implements Lookup {}

  /** No copy younger than the maximum age is cached. */
  public record Unavailable() implements Lookup {}

  private record Snapshot(List<GatewayKey> keys, Instant fetchedAt) {
    @Nullable GatewayKey find(String kid, Algorithm algorithm) {
      for (GatewayKey key : keys) {
        if (key.kid().equals(kid) && key.algorithm() == algorithm) {
          return key;
        }
      }
      return null;
    }
  }

  /** Starts the background fetch: now, then every {@link #REFRESH_INTERVAL}. */
  public synchronized void start() {
    if (scheduler != null) {
      return;
    }
    ScheduledExecutorService executor =
        Executors.newSingleThreadScheduledExecutor(r -> {
          Thread thread = new Thread(r, "ova-gateway-jwks");
          thread.setDaemon(true);
          return thread;
        });
    // refreshQuietly never throws, so the returned future carries no failure worth checking
    var unused =
        executor.scheduleWithFixedDelay(
            this::refreshQuietly, 0, REFRESH_INTERVAL.toSeconds(), TimeUnit.SECONDS);
    scheduler = executor;
  }

  @Override
  public synchronized void close() {
    if (scheduler != null) {
      scheduler.shutdownNow();
      scheduler = null;
    }
  }

  /**
   * Fetches the JWKS once and replaces the cached copy if the fetch succeeds.
   *
   * @return {@code true} if a new copy is cached
   */
  public boolean refresh() {
    FetchResult result = fetcher.get(url, "application/jwk-set+json, application/json");
    if (!(result instanceof FetchResult.Fetched fetched)) {
      FetchResult.Failed failed = (FetchResult.Failed) result;
      LOG.warn(
          "gateway JWKS fetch failed: {}{} ({})",
          failed.failure(),
          failed.status() == 0 ? "" : " " + failed.status(),
          printable(url));
      return false;
    }
    Optional<List<GatewayKey>> keys = JwksReader.read(fetched.body());
    if (keys.isEmpty()) {
      LOG.warn("gateway JWKS refused: not a public JWKS ({})", printable(url));
      return false;
    }
    snapshot = new Snapshot(keys.get(), clock.instant());
    LOG.info("gateway JWKS fetched: {} usable key(s) ({})", keys.get().size(), printable(url));
    return true;
  }

  private void refreshQuietly() {
    try {
      refresh();
    } catch (RuntimeException e) {
      LOG.warn("gateway JWKS fetch failed: {}", e.getClass().getSimpleName());
    }
  }

  /**
   * Looks up a key; an unknown {@code kid} (or no usable copy) causes one extra fetch if none was
   * made in the last {@link #UNKNOWN_KID_INTERVAL}.
   *
   * @param kid the key id from the token
   * @param algorithm the algorithm from the token
   * @return the key, unknown, or unavailable
   */
  public Lookup lookup(String kid, Algorithm algorithm) {
    Lookup cached = cached(kid, algorithm);
    if (cached instanceof Found) {
      return cached;
    }
    demand.lock();
    try {
      // another request may have fetched while this one waited
      cached = cached(kid, algorithm);
      if (cached instanceof Found) {
        return cached;
      }
      Instant now = clock.instant();
      if (lastExtraFetch == null || !now.isBefore(lastExtraFetch.plus(UNKNOWN_KID_INTERVAL))) {
        lastExtraFetch = now;
        refresh();
        cached = cached(kid, algorithm);
      }
      return cached;
    } finally {
      demand.unlock();
    }
  }

  private Lookup cached(String kid, Algorithm algorithm) {
    Snapshot current = snapshot;
    if (current == null || !usable(current)) {
      return new Unavailable();
    }
    GatewayKey key = current.find(kid, algorithm);
    return key == null ? new Unknown() : new Found(key);
  }

  private boolean usable(Snapshot current) {
    return clock.instant().isBefore(current.fetchedAt().plus(maxAge));
  }

  /**
   * Tells whether a copy younger than the maximum age is cached (for the health component of
   * PROJ-3).
   *
   * @return {@code true} if signed-in calls can be checked
   */
  public boolean hasUsableCopy() {
    Snapshot current = snapshot;
    return current != null && usable(current);
  }

  /**
   * Returns when the cached copy was fetched.
   *
   * @return the time, empty if nothing was fetched yet
   */
  public Optional<Instant> fetchedAt() {
    Snapshot current = snapshot;
    return current == null ? Optional.empty() : Optional.of(current.fetchedAt());
  }

  /** A URL for logs: scheme, host, port and path, never the query. */
  static String printable(URI url) {
    return url.getScheme()
        + "://"
        + url.getHost()
        + (url.getPort() == -1 ? "" : ":" + url.getPort())
        + (url.getRawPath() == null ? "" : url.getRawPath());
  }
}
