package org.openfitnessframework.off.evaluator.resolve;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.evaluator.fetch.FetchLocation;

/**
 * Where artifacts are looked up and the limits of their retrieval.
 *
 * @param ofc the OFC base ({@code OVA_OFC_BASE_URL}); {@code null} if none
 * @param mirrors the mirror bases in their configured order ({@code OVA_FETCH_MIRRORS})
 * @param idPrefixes the prefixes under which an {@code id} may be fetched ({@code
 *     OVA_FETCH_ID_PREFIXES})
 * @param fetchTimeout most time for one fetch ({@code OVA_FETCH_TIMEOUT})
 * @param parallelism most fetches at the same time on this instance ({@code OVA_FETCH_PARALLELISM})
 * @param deadline most time for one resolution ({@code OVA_RESOLVE_DEADLINE})
 * @param cacheBytes most bytes in the cache ({@code OVA_FETCH_CACHE_BYTES})
 */
public record ResolverSettings(
    @Nullable FetchLocation ofc,
    List<FetchLocation> mirrors,
    List<FetchLocation> idPrefixes,
    Duration fetchTimeout,
    int parallelism,
    Duration deadline,
    long cacheBytes) {

  /** Default of {@code OVA_FETCH_TIMEOUT}. */
  public static final Duration DEFAULT_FETCH_TIMEOUT = Duration.ofSeconds(30);

  /** Default of {@code OVA_FETCH_PARALLELISM}. */
  public static final int DEFAULT_PARALLELISM = 64;

  /** Default of {@code OVA_RESOLVE_DEADLINE}. */
  public static final Duration DEFAULT_DEADLINE = Duration.ofMinutes(2);

  /** Default of {@code OVA_FETCH_CACHE_BYTES}: 64 MiB. */
  public static final long DEFAULT_CACHE_BYTES = 64L * 1024 * 1024;

  /** Checks the values. */
  public ResolverSettings {
    mirrors = List.copyOf(mirrors);
    idPrefixes = List.copyOf(idPrefixes);
    Objects.requireNonNull(fetchTimeout, "fetchTimeout");
    Objects.requireNonNull(deadline, "deadline");
    if (fetchTimeout.isNegative() || fetchTimeout.isZero()) {
      throw new IllegalArgumentException("the fetch timeout must be longer than zero");
    }
    if (deadline.isNegative() || deadline.isZero()) {
      throw new IllegalArgumentException("the deadline must be longer than zero");
    }
    if (parallelism <= 0 || cacheBytes <= 0) {
      throw new IllegalArgumentException("parallelism and cache size must be positive");
    }
  }

  /**
   * Supplied files and trust policies only, no network source, default limits (AC-3).
   *
   * @return the settings
   */
  public static ResolverSettings offline() {
    return new ResolverSettings(
        null,
        List.of(),
        List.of(),
        DEFAULT_FETCH_TIMEOUT,
        DEFAULT_PARALLELISM,
        DEFAULT_DEADLINE,
        DEFAULT_CACHE_BYTES);
  }

  /**
   * Tells whether any network source is configured.
   *
   * @return {@code true} if the OFC, a mirror or an {@code id} prefix is set
   */
  public boolean hasNetworkSources() {
    return ofc != null || !mirrors.isEmpty() || !idPrefixes.isEmpty();
  }
}
