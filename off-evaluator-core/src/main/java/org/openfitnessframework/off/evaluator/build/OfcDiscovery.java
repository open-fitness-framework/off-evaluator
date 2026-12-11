package org.openfitnessframework.off.evaluator.build;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonLimits;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.evaluator.fetch.Allowance;
import org.openfitnessframework.off.evaluator.fetch.FetchLimits;
import org.openfitnessframework.off.evaluator.fetch.FetchLocation;
import org.openfitnessframework.off.evaluator.fetch.FetchResult;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;
import org.openfitnessframework.off.evaluator.fetch.Fetcher;
import org.openfitnessframework.off.evaluator.fetch.HostResolver;
import org.openfitnessframework.off.evaluator.observe.CoreMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Reads the OFC's search pages for a build (AC-11, AC-13, AC-17 to AC-19, AC-34): the profiles that
 * serve a purpose, and every report listed for an asset with withdrawn reports included. Each
 * following page is asked under the configured base with the same filters and the {@code cursor}
 * taken from the previous page's {@code next}; {@code next} itself is never fetched. Pages go
 * through the one fetcher (Section 13 controls), at most 16 MiB each, and their bytes are held in
 * the build's allowance while they are read. Any failure on any page ends the search: a build never
 * uses a partial set. Thread-safe.
 */
public final class OfcDiscovery {

  /** Most bytes of one search page (AC-18). */
  public static final int MAX_PAGE_BYTES = 16 * 1024 * 1024;

  /** Most reports off-core evaluates; more stops the search (AC-17). */
  public static final int MAX_REPORTS = 10_000;

  /** Most time to connect for one page. */
  static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);

  /** {@code target} of a profile search. */
  public static final String PROFILES = "profiles";

  /** {@code target} of a report search. */
  public static final String REPORTS = "reports";

  /** Metric result of a valid page. */
  static final String OK = "ok";

  /** Metric result of a page the OFC did not deliver. */
  static final String UNAVAILABLE = "unavailable";

  /** Metric result of a page that is not a valid page. */
  static final String INVALID = "invalid";

  private static final String ACCEPT = "application/json";

  private static final Logger LOG = LoggerFactory.getLogger(OfcDiscovery.class);

  private final FetchLocation ofc;
  private final Fetcher fetcher;
  private final Clock clock;
  private final CoreMetrics metrics;

  /**
   * Creates the discovery.
   *
   * @param ofc the OFC base ({@code OVA_OFC_BASE_URL})
   * @param rules the fetch rules
   * @param hosts resolves host names
   * @param timeout most time for one page ({@code OVA_FETCH_TIMEOUT})
   * @param clock for {@code searchedAt} and the deadline
   * @param metrics counts every page asked
   */
  public OfcDiscovery(
      FetchLocation ofc,
      FetchRules rules,
      HostResolver hosts,
      Duration timeout,
      Clock clock,
      CoreMetrics metrics) {
    this(
        ofc,
        new Fetcher(rules, hosts, new FetchLimits(MAX_PAGE_BYTES, CONNECT_TIMEOUT, timeout, 0)),
        clock,
        metrics);
  }

  OfcDiscovery(FetchLocation ofc, Fetcher fetcher, Clock clock, CoreMetrics metrics) {
    this.ofc = Objects.requireNonNull(ofc, "ofc");
    this.fetcher = Objects.requireNonNull(fetcher, "fetcher");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.metrics = Objects.requireNonNull(metrics, "metrics");
  }

  /**
   * The OFC base.
   *
   * @return the base
   */
  public FetchLocation base() {
    return ofc;
  }

  /** A profile the OFC lists for a purpose. */
  public record ListedProfile(String id, String version, Digest digest) {
    /** Checks that nothing is missing. */
    public ListedProfile {
      Objects.requireNonNull(id, "id");
      Objects.requireNonNull(version, "version");
      Objects.requireNonNull(digest, "digest");
    }
  }

  /** The end of a search. */
  public sealed interface Search<T> {
    /**
     * Every page was read.
     *
     * @param value what was found
     */
    record Found<T>(T value) implements Search<T> {}

    /**
     * A page failed or the deadline passed ({@code 503 OFC_UNAVAILABLE}).
     *
     * @param cause {@code status <n>}, {@code timeout}, {@code connection}, {@code refused}, {@code
     *     redirect}, {@code too-large}, {@code invalid-page} or {@code deadline}
     */
    record Unavailable<T>(String cause) implements Search<T> {}
  }

  /**
   * The reports found for an asset.
   *
   * @param pinned the reports to pin, sorted by digest value, each digest once
   * @param searchedAt when the first page was asked, whole seconds
   * @param pages pages read
   * @param listed items listed
   * @param notYetValid items left out because their {@code validFrom} is after {@code evaluatedAt}
   * @param withdrawnPinned pinned reports the OFC lists as withdrawn
   * @param stopped whether the search stopped after more than 10,000 reports
   * @param issuers the distinct issuers the OFC listed for the pinned reports, sorted; empty unless
   *     asked for (PROJ-12, AC-2)
   */
  public record Reports(
      List<ArtifactRef> pinned,
      Instant searchedAt,
      int pages,
      int listed,
      int notYetValid,
      int withdrawnPinned,
      boolean stopped,
      List<String> issuers) {
    /** Copies the lists. */
    public Reports {
      pinned = List.copyOf(pinned);
      Objects.requireNonNull(searchedAt, "searchedAt");
      issuers = List.copyOf(issuers);
    }
  }

  /**
   * Lists every profile the OFC holds for a purpose, withdrawn ones excluded (AC-11).
   *
   * @param purpose the purpose URI
   * @param allowance holds each page's bytes while it is read
   * @param requestId sent as {@code X-Request-Id}, {@code null} for none
   * @param deadline the build's deadline
   * @return the distinct profiles, sorted by {@code id}, then digest value, or why not
   * @throws InterruptedException if interrupted while waiting for the allowance
   */
  public Search<List<ListedProfile>> profiles(
      String purpose, Allowance allowance, @Nullable String requestId, Instant deadline)
      throws InterruptedException {
    Map<String, ListedProfile> found = new TreeMap<>();
    long start = System.nanoTime();
    Paged paged =
        pages(
            PROFILES,
            cursor -> ofc.profiles(purpose, cursor),
            item -> {
              ListedProfile profile = profile(item);
              if (profile == null) {
                return Step.INVALID;
              }
              found.putIfAbsent(profile.id() + "\n" + profile.digest().value(), profile);
              return Step.NEXT;
            },
            () -> false,
            allowance,
            requestId,
            deadline);
    if (paged.cause() != null) {
      failed(PROFILES, paged, start);
      return new Search.Unavailable<>(paged.cause());
    }
    List<ListedProfile> profiles = new ArrayList<>(found.values());
    profiles.sort(Comparator.comparing(ListedProfile::id).thenComparing(p -> p.digest().value()));
    return new Search.Found<>(List.copyOf(profiles));
  }

  /**
   * Lists every report the OFC holds for an asset, withdrawn ones included, and keeps those valid
   * at {@code evaluatedAt} (AC-13 to AC-15, AC-17).
   *
   * @param assetId the subject's {@code assetId}
   * @param evaluatedAt the request's {@code evaluatedAt}
   * @param allowance holds each page's bytes while it is read
   * @param requestId sent as {@code X-Request-Id}, {@code null} for none
   * @param deadline the build's deadline
   * @return the reports to pin with the counts, or why not
   * @throws InterruptedException if interrupted while waiting for the allowance
   */
  public Search<Reports> reports(
      String assetId,
      Instant evaluatedAt,
      Allowance allowance,
      @Nullable String requestId,
      Instant deadline)
      throws InterruptedException {
    return reports(assetId, evaluatedAt, false, allowance, requestId, deadline);
  }

  /**
   * Lists every report the OFC holds for an asset as {@link #reports(String, Instant, Allowance,
   * String, Instant)} does, and with {@code issuers} also the issuers the OFC lists for the pinned
   * reports (PROJ-12, AC-2); a pinned report listed without one then makes its page invalid.
   *
   * @param assetId the subject's {@code assetId}
   * @param evaluatedAt the request's {@code evaluatedAt}
   * @param issuers whether the issuers are needed (open trust)
   * @param allowance holds each page's bytes while it is read
   * @param requestId sent as {@code X-Request-Id}, {@code null} for none
   * @param deadline the build's deadline
   * @return the reports to pin with the counts, or why not
   * @throws InterruptedException if interrupted while waiting for the allowance
   */
  public Search<Reports> reports(
      String assetId,
      Instant evaluatedAt,
      boolean issuers,
      Allowance allowance,
      @Nullable String requestId,
      Instant deadline)
      throws InterruptedException {
    Instant searchedAt = clock.instant().truncatedTo(ChronoUnit.SECONDS);
    long start = System.nanoTime();
    Map<String, String> pinned = new LinkedHashMap<>();
    Set<String> withdrawn = new HashSet<>();
    Set<String> listedIssuers = new TreeSet<>();
    int[] counts = new int[2]; // listed, notYetValid
    Paged paged =
        pages(
            REPORTS,
            cursor -> ofc.reports(assetId, cursor),
            item -> {
              ListedReport report = report(item);
              if (report == null) {
                return Step.INVALID;
              }
              counts[0]++;
              if (report.validFrom().isAfter(evaluatedAt)) {
                counts[1]++;
                return Step.NEXT;
              }
              if (issuers) {
                String issuer = string(item, "issuer");
                if (issuer == null) {
                  return Step.INVALID;
                }
                listedIssuers.add(issuer);
              }
              pinned.merge(report.digest(), report.id(), (a, b) -> a.compareTo(b) <= 0 ? a : b);
              if (report.withdrawn()) {
                withdrawn.add(report.digest());
              }
              return Step.NEXT;
            },
            () -> pinned.size() > MAX_REPORTS,
            allowance,
            requestId,
            deadline);
    if (paged.cause() != null) {
      failed(REPORTS, paged, start);
      return new Search.Unavailable<>(paged.cause());
    }
    List<ArtifactRef> refs = new ArrayList<>(pinned.size());
    new TreeMap<>(pinned)
        .forEach((digest, id) -> refs.add(new ArtifactRef(id, new Digest(Digest.SHA_256, digest))));
    Reports reports =
        new Reports(
            refs,
            searchedAt,
            paged.pages(),
            counts[0],
            counts[1],
            withdrawn.size(),
            paged.stopped(),
            List.copyOf(listedIssuers));
    LOG.atInfo()
        .setMessage("discovery.searched")
        .addKeyValue("pages", reports.pages())
        .addKeyValue("listed", reports.listed())
        .addKeyValue("pinned", reports.pinned().size())
        .addKeyValue("notYetValid", reports.notYetValid())
        .addKeyValue("stopped", reports.stopped())
        .addKeyValue("durationMs", (System.nanoTime() - start) / 1_000_000)
        .log();
    return new Search.Found<>(reports);
  }

  private void failed(String target, Paged paged, long start) {
    LOG.atWarn()
        .setMessage("discovery.failed")
        .addKeyValue("target", target)
        .addKeyValue("cause", paged.cause())
        .addKeyValue("pages", paged.pages())
        .addKeyValue("durationMs", (System.nanoTime() - start) / 1_000_000)
        .log();
  }

  /** What to do after an item. */
  private enum Step {
    NEXT,
    INVALID
  }

  /** The end of reading pages: a cause when they failed. */
  private record Paged(int pages, boolean stopped, @Nullable String cause) {}

  private Paged pages(
      String target,
      Function<@Nullable String, FetchLocation> page,
      Function<JsonObject, Step> visit,
      java.util.function.BooleanSupplier stop,
      Allowance allowance,
      @Nullable String requestId,
      Instant deadline)
      throws InterruptedException {
    String cursor = null;
    int pages = 0;
    while (true) {
      if (!clock.instant().isBefore(deadline)) {
        return new Paged(pages, false, "deadline");
      }
      if (Thread.currentThread().isInterrupted()) {
        throw new InterruptedException("discovery cancelled");
      }
      FetchResult result = fetcher.get(page.apply(cursor), ACCEPT, allowance, requestId);
      pages++;
      byte[] body;
      switch (result) {
        case FetchResult.Failed failed -> {
          metrics.discoverySearch(target, UNAVAILABLE);
          return new Paged(pages, false, cause(failed));
        }
        case FetchResult.Fetched fetched -> {
          body = fetched.body();
          if (fetched.status() != 200) {
            allowance.give(body.length);
            metrics.discoverySearch(target, UNAVAILABLE);
            return new Paged(pages, false, "status " + fetched.status());
          }
        }
      }
      Page parsed;
      try {
        parsed = page(body);
      } finally {
        // AC-19: the page's bytes count only while it is read
        allowance.give(body.length);
      }
      if (parsed == null) {
        metrics.discoverySearch(target, INVALID);
        return new Paged(pages, false, "invalid-page");
      }
      for (JsonValue item : parsed.items()) {
        if (!(item instanceof JsonObject object) || visit.apply(object) == Step.INVALID) {
          metrics.discoverySearch(target, INVALID);
          return new Paged(pages, false, "invalid-page");
        }
      }
      metrics.discoverySearch(target, OK);
      if (!clock.instant().isBefore(deadline)) {
        return new Paged(pages, false, "deadline");
      }
      if (stop.getAsBoolean()) {
        return new Paged(pages, true, null);
      }
      if (parsed.next() == null) {
        return new Paged(pages, false, null);
      }
      cursor = parsed.next();
    }
  }

  private static String cause(FetchResult.Failed failed) {
    return switch (failed.failure()) {
      case HTTP_STATUS -> "status " + failed.status();
      case REDIRECT -> "redirect";
      case TOO_LARGE -> "too-large";
      case TIMEOUT -> "timeout";
      case URL_REFUSED, ADDRESS_REFUSED -> "refused";
      case UNRESOLVABLE, CONNECT_FAILED, TLS_FAILED, MALFORMED_RESPONSE -> "connection";
    };
  }

  /** A valid page: its items and the cursor of the next page, {@code null} on the last. */
  private record Page(List<JsonValue> items, @Nullable String next) {}

  /** The page form the builder relies on; other members are ignored. */
  private static @Nullable Page page(byte[] body) {
    Validation<JsonValue> parsed = OffJson.parse(body, JsonLimits.DEFAULTS);
    if (!parsed.isValid() || !(parsed.value() instanceof JsonObject object)) {
      return null;
    }
    if (!(object.get("items").orElse(null) instanceof JsonArray items)) {
      return null;
    }
    JsonValue next = object.get("next").orElse(null);
    if (next == null) {
      return new Page(items.elements(), null);
    }
    if (!(next instanceof JsonString link)) {
      return null;
    }
    String cursor = cursorOf(link.value());
    return cursor == null ? null : new Page(items.elements(), cursor);
  }

  /**
   * The {@code cursor} query value of a {@code next} link, percent-decoded; {@code null} unless the
   * link has exactly one non-empty {@code cursor}.
   */
  static @Nullable String cursorOf(String next) {
    int hash = next.indexOf('#');
    String link = hash >= 0 ? next.substring(0, hash) : next;
    int question = link.indexOf('?');
    if (question < 0) {
      return null;
    }
    String found = null;
    for (String parameter : link.substring(question + 1).split("&", -1)) {
      int equals = parameter.indexOf('=');
      String name = equals < 0 ? parameter : parameter.substring(0, equals);
      if (!name.equals("cursor")) {
        continue;
      }
      if (found != null || equals < 0) {
        return null;
      }
      found = decode(parameter.substring(equals + 1));
      if (found == null || found.isEmpty()) {
        return null;
      }
    }
    return found;
  }

  /** Percent-decodes as UTF-8; {@code +} stays a plus sign. */
  private static @Nullable String decode(String value) {
    byte[] out = new byte[value.length()];
    int n = 0;
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      if (c == '%') {
        if (i + 2 >= value.length()) {
          return null;
        }
        int high = Character.digit(value.charAt(i + 1), 16);
        int low = Character.digit(value.charAt(i + 2), 16);
        if (high < 0 || low < 0) {
          return null;
        }
        out[n++] = (byte) (high * 16 + low);
        i += 2;
      } else if (c > 0x7f) {
        return null;
      } else {
        out[n++] = (byte) c;
      }
    }
    return new String(out, 0, n, StandardCharsets.UTF_8);
  }

  private static @Nullable ListedProfile profile(JsonObject item) {
    String id = string(item, "id");
    String version = string(item, "version");
    Digest digest = digest(item);
    if (id == null || version == null || digest == null) {
      return null;
    }
    return new ListedProfile(id, version, digest);
  }

  /** A listed report as the builder uses it. */
  private record ListedReport(String id, String digest, Instant validFrom, boolean withdrawn) {}

  private @Nullable ListedReport report(JsonObject item) {
    Digest digest = digest(item);
    String href = string(item, "href");
    String validFrom = string(item, "validFrom");
    JsonValue withdrawnAt = item.get("withdrawnAt").orElse(null);
    if (digest == null || href == null || validFrom == null) {
      return null;
    }
    if (withdrawnAt != null && !(withdrawnAt instanceof JsonString)) {
      return null;
    }
    Instant from = time(validFrom);
    String id = ofc.listed(href).orElse(null);
    if (from == null || id == null) {
      return null;
    }
    return new ListedReport(id, digest.value(), from, withdrawnAt != null);
  }

  private static @Nullable String string(JsonObject item, String name) {
    return item.get(name).orElse(null) instanceof JsonString s ? s.value() : null;
  }

  private static @Nullable Digest digest(JsonObject item) {
    if (!(item.get("digest").orElse(null) instanceof JsonObject digest)) {
      return null;
    }
    String algorithm = string(digest, "algorithm");
    String value = string(digest, "value");
    if (!Digest.SHA_256.equals(algorithm) || value == null || !isHex(value)) {
      return null;
    }
    return new Digest(Digest.SHA_256, value);
  }

  private static boolean isHex(String value) {
    return value.length() == 64
        && value.chars().allMatch(c -> (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'));
  }

  /** An RFC 3339 time, or {@code null}. */
  static @Nullable Instant time(String value) {
    try {
      return OffsetDateTime.parse(
              value.toUpperCase(Locale.ROOT), DateTimeFormatter.ISO_OFFSET_DATE_TIME)
          .toInstant();
    } catch (DateTimeParseException e) {
      return null;
    }
  }
}
