package org.openfitnessframework.off.evaluator.server.config;

import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.evaluator.fetch.FetchLocation;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;
import org.openfitnessframework.off.evaluator.resolve.ResolverSettings;

/**
 * Reads the resolver's settings (PROJ-6, AC-1, AC-2): the OFC base, mirrors and {@code id}
 * prefixes, and the limits of retrieval. A bad value names the setting, never the URL.
 */
public final class ResolveConfiguration {

  /** Base URL of the OFC; artifacts are read at {@code artifacts/sha256/<hex>} under it. */
  public static final String OFC_BASE_URL = "OVA_OFC_BASE_URL";

  /** Comma-separated base URLs of mirrors with the OFC's layout. */
  public static final String MIRRORS = "OVA_FETCH_MIRRORS";

  /** Comma-separated prefixes under which an artifact's {@code id} may be fetched. */
  public static final String ID_PREFIXES = "OVA_FETCH_ID_PREFIXES";

  /** Most time for one fetch: an ISO 8601 duration or whole seconds. */
  public static final String FETCH_TIMEOUT = "OVA_FETCH_TIMEOUT";

  /** Most fetches at the same time on one instance. */
  public static final String PARALLELISM = "OVA_FETCH_PARALLELISM";

  /** Most time for the resolution of one evaluation: an ISO 8601 duration or whole seconds. */
  public static final String DEADLINE = "OVA_RESOLVE_DEADLINE";

  /** Most bytes in the artifact cache. */
  public static final String CACHE_BYTES = "OVA_FETCH_CACHE_BYTES";

  private ResolveConfiguration() {}

  /**
   * Builds the resolver settings from the given environment.
   *
   * @param environment environment variables
   * @param fetchRules the fetcher's rules, which decide whether an {@code http} URL is allowed
   * @return the settings
   * @throws ConfigurationException if a value is unusable
   */
  public static ResolverSettings fromEnvironment(
      Map<String, String> environment, FetchRules fetchRules) {
    @Nullable String ofcValue = value(environment, OFC_BASE_URL);
    FetchLocation ofc = ofcValue == null ? null : base(OFC_BASE_URL, ofcValue, fetchRules);
    return new ResolverSettings(
        ofc,
        bases(environment, MIRRORS, fetchRules),
        bases(environment, ID_PREFIXES, fetchRules),
        Durations.positive(
            FETCH_TIMEOUT,
            value(environment, FETCH_TIMEOUT),
            ResolverSettings.DEFAULT_FETCH_TIMEOUT),
        (int)
            positiveNumber(
                PARALLELISM,
                value(environment, PARALLELISM),
                ResolverSettings.DEFAULT_PARALLELISM,
                Integer.MAX_VALUE),
        Durations.positive(
            DEADLINE, value(environment, DEADLINE), ResolverSettings.DEFAULT_DEADLINE),
        positiveNumber(
            CACHE_BYTES,
            value(environment, CACHE_BYTES),
            ResolverSettings.DEFAULT_CACHE_BYTES,
            Long.MAX_VALUE));
  }

  private static List<FetchLocation> bases(
      Map<String, String> environment, String name, FetchRules rules) {
    @Nullable String list = value(environment, name);
    List<FetchLocation> bases = new ArrayList<>();
    if (list == null) {
      return bases;
    }
    String[] parts = list.split(",", -1);
    for (int i = 0; i < parts.length; i++) {
      if (parts[i].isBlank()) {
        throw new ConfigurationException(name + ": entry " + (i + 1) + " is empty");
      }
      bases.add(base(name + ": entry " + (i + 1), parts[i], rules));
    }
    return bases;
  }

  private static FetchLocation base(String what, String value, FetchRules rules) {
    try {
      return FetchLocation.base(value, rules);
    } catch (IllegalArgumentException e) {
      throw new ConfigurationException(what + ": " + e.getMessage());
    }
  }

  private static long positiveNumber(String name, @Nullable String value, long fallback, long max) {
    if (value == null) {
      return fallback;
    }
    long number;
    try {
      if (!value.chars().allMatch(c -> c >= '0' && c <= '9')) {
        throw new NumberFormatException();
      }
      number = Long.parseLong(value);
    } catch (NumberFormatException e) {
      throw new ConfigurationException(name + " must be a whole number greater than zero");
    }
    if (number <= 0 || number > max) {
      throw new ConfigurationException(
          name + " must be a whole number greater than zero and at most " + max);
    }
    return number;
  }

  private static @Nullable String value(Map<String, String> environment, String name) {
    @Nullable String value = environment.get(name);
    return value == null || value.isBlank() ? null : value.strip();
  }

  /** Durations as {@code OVA_GATEWAY_JWKS_MAX_AGE}: an ISO 8601 duration or whole seconds. */
  static final class Durations {
    private Durations() {}

    static Duration positive(String name, @Nullable String value, Duration fallback) {
      if (value == null) {
        return fallback;
      }
      Duration duration;
      try {
        duration =
            value.chars().allMatch(c -> c >= '0' && c <= '9') && value.length() <= 12
                ? Duration.ofSeconds(Long.parseLong(value))
                : Duration.parse(value);
      } catch (DateTimeParseException | ArithmeticException e) {
        throw new ConfigurationException(
            name + " must be an ISO 8601 duration such as PT1H, or whole seconds");
      }
      if (duration.isNegative() || duration.isZero()) {
        throw new ConfigurationException(name + " must be longer than zero");
      }
      return duration;
    }
  }
}
