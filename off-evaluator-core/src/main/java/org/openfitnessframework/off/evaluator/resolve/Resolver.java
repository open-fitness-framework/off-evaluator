package org.openfitnessframework.off.evaluator.resolve;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.canon.Digests;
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
import org.openfitnessframework.off.evaluator.observe.LogContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import org.slf4j.spi.LoggingEventBuilder;

/**
 * Loads and verifies every artifact a request pins, before off-core evaluates (PROJ-6). Each
 * distinct artifact asks the sources in a fixed order, each only if configured and eligible:
 * supplied files, the policy store (trust policy only), the cache, the OFC, the mirrors in their
 * order, the {@code id} location. The first source with bytes of the pinned digest within 16 MiB
 * decides. Different artifacts are resolved side by side, at most {@link #FETCHES_PER_EVALUATION}
 * fetches per resolution and {@code OVA_FETCH_PARALLELISM} per instance. Thread-safe; one instance
 * per process.
 */
public final class Resolver {

  /** Largest artifact: 16 MiB (off-core's limit per artifact). */
  public static final int MAX_ARTIFACT_BYTES = 16 * 1024 * 1024;

  /**
   * Most bytes of all resolved artifacts of one evaluation that may be configured: 256 MiB
   * (off-core's own total). Also the total of a resolver created without one.
   */
  public static final long MAX_TOTAL_BYTES = 256L * 1024 * 1024;

  /**
   * Bytes a resolution may take beyond its total before {@link TotalGuard} ends it: each fetch
   * reserves up to 64 KiB ahead of the bytes it has read.
   */
  static final long RESERVE_SLACK = 16L * 64 * 1024;

  /** Most fetches at the same time for one evaluation. */
  public static final int FETCHES_PER_EVALUATION = 16;

  /** Most time to connect for one fetch. */
  public static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);

  /** Source name of supplied files. */
  public static final String SUPPLIED = "supplied";

  /** Source name of the policy store. */
  public static final String POLICY_STORE = "policy-store";

  /** Source name of the OFC. */
  public static final String OFC = "ofc";

  /** Prefix of the mirrors' source names: {@code mirror-1}, {@code mirror-2}, … */
  public static final String MIRROR = "mirror-";

  /** Source name of the {@code id} location. */
  public static final String ID_LOCATION = "id-location";

  /** Most bytes read from an error body (the OFC's {@code 410} problem). */
  static final int ERROR_BODY_BYTES = 4096;

  /** How often the deadline is checked against the clock while waiting. */
  static final long POLL_MILLIS = 20;

  private static final Logger LOG = LoggerFactory.getLogger(Resolver.class);

  private static final String ACCEPT = "*/*";

  /** The metric result of a source that delivered the artifact. */
  static final String RESOLVED = "resolved";

  private static final Pattern RFC_3339 =
      Pattern.compile(
          "\\d{4}-\\d{2}-\\d{2}[Tt]\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?([Zz]|[+-]\\d{2}:\\d{2})");

  private final ResolverSettings settings;
  private final FetchRules rules;
  private final @Nullable Fetcher fetcher;
  private final @Nullable TrustPolicySource policies;
  private final Clock clock;
  private final ArtifactCache cache;
  private final Semaphore instancePermits;
  private final long maxTotalBytes;
  private final CoreMetrics metrics;

  /**
   * Creates the resolver.
   *
   * @param settings sources and limits
   * @param rules the fetch rules (allowlist, extra CA certificates)
   * @param hostResolver resolves host names for the fetcher
   * @param policies the only source of trust policies; {@code null} if there is none
   * @param clock decides the deadline
   */
  public Resolver(
      ResolverSettings settings,
      FetchRules rules,
      HostResolver hostResolver,
      @Nullable TrustPolicySource policies,
      Clock clock) {
    this(settings, rules, hostResolver, policies, clock, MAX_TOTAL_BYTES);
  }

  /**
   * Creates the resolver with a total for all artifacts of one evaluation ({@code
   * OVA_EVALUATION_MAX_TOTAL_BYTES}, PROJ-7, AC-47).
   *
   * @param settings sources and limits
   * @param rules the fetch rules (allowlist, extra CA certificates)
   * @param hostResolver resolves host names for the fetcher
   * @param policies the only source of trust policies; {@code null} if there is none
   * @param clock decides the deadline
   * @param maxTotalBytes most bytes of all resolved artifacts of one evaluation, greater than zero
   *     and at most {@link #MAX_TOTAL_BYTES}
   */
  public Resolver(
      ResolverSettings settings,
      FetchRules rules,
      HostResolver hostResolver,
      @Nullable TrustPolicySource policies,
      Clock clock,
      long maxTotalBytes) {
    this(settings, rules, hostResolver, policies, clock, maxTotalBytes, CoreMetrics.NONE);
  }

  /**
   * Creates the resolver with a total for all artifacts of one evaluation and the metrics it
   * reports to (PROJ-13).
   *
   * @param settings sources and limits
   * @param rules the fetch rules (allowlist, extra CA certificates)
   * @param hostResolver resolves host names for the fetcher
   * @param policies the only source of trust policies; {@code null} if there is none
   * @param clock decides the deadline
   * @param maxTotalBytes most bytes of all resolved artifacts of one evaluation, greater than zero
   *     and at most {@link #MAX_TOTAL_BYTES}
   * @param metrics receives each source's answer and each fetch's duration
   */
  public Resolver(
      ResolverSettings settings,
      FetchRules rules,
      HostResolver hostResolver,
      @Nullable TrustPolicySource policies,
      Clock clock,
      long maxTotalBytes,
      CoreMetrics metrics) {
    this.metrics = Objects.requireNonNull(metrics, "metrics");
    this.settings = Objects.requireNonNull(settings, "settings");
    this.rules = Objects.requireNonNull(rules, "rules");
    this.policies = policies;
    this.clock = Objects.requireNonNull(clock, "clock");
    this.fetcher =
        settings.hasNetworkSources()
            ? new Fetcher(
                rules,
                hostResolver,
                new FetchLimits(
                    MAX_ARTIFACT_BYTES, CONNECT_TIMEOUT, settings.fetchTimeout(), ERROR_BODY_BYTES))
            : null;
    this.cache = new ArtifactCache(settings.cacheBytes());
    this.instancePermits = new Semaphore(settings.parallelism(), true);
    if (maxTotalBytes <= 0 || maxTotalBytes > MAX_TOTAL_BYTES) {
      throw new IllegalArgumentException("maxTotalBytes out of range");
    }
    this.maxTotalBytes = maxTotalBytes;
  }

  /**
   * The total for all resolved artifacts of one evaluation.
   *
   * @return bytes
   */
  public long maxTotalBytes() {
    return maxTotalBytes;
  }

  /**
   * Bytes the artifact cache holds now (PROJ-13, {@code ova_fetch_cache_bytes}).
   *
   * @return bytes
   */
  public long cacheBytes() {
    return cache.size();
  }

  /**
   * The settings.
   *
   * @return sources and limits
   */
  public ResolverSettings settings() {
    return settings;
  }

  /**
   * Resolves every pinned artifact.
   *
   * @param organisation the caller's organisation, for the trust policy; {@code null} if none
   * @param supplied files the caller supplied, matched by the SHA-256 the OVA computes
   * @param pinned the pinned artifacts
   * @return the verified bytes and the record, or the limit that ended the resolution
   * @throws RuntimeException the trust policy source's failure, e.g. the policy store is down
   */
  public ResolveResult resolve(
      @Nullable String organisation, List<byte[]> supplied, PinnedArtifacts pinned) {
    return resolve(organisation, supplied, pinned, Allowance.NONE);
  }

  /**
   * Resolves every pinned artifact, taking the bytes it holds from an allowance (PROJ-7, AC-39):
   * the bytes each fetch receives, cache hits and store policies. Supplied files are not taken
   * again. Bytes of a fetch that resolves nothing are given back; resolved bytes stay taken.
   *
   * @param organisation the caller's organisation, for the trust policy; {@code null} if none
   * @param supplied files the caller supplied, matched by the SHA-256 the OVA computes
   * @param pinned the pinned artifacts
   * @param allowance the evaluation's allowance
   * @return the verified bytes and the record, or the limit that ended the resolution
   * @throws RuntimeException the trust policy source's or the allowance's failure
   */
  public ResolveResult resolve(
      @Nullable String organisation,
      List<byte[]> supplied,
      PinnedArtifacts pinned,
      Allowance allowance) {
    return resolve(organisation, supplied, pinned, allowance, null);
  }

  /**
   * Resolves every pinned artifact as {@link #resolve(String, List, PinnedArtifacts, Allowance)},
   * and sends the request id with every fetch from the OFC, and only there (PROJ-13, AC-9). The
   * fetch threads log with the request id.
   *
   * @param organisation the caller's organisation, for the trust policy; {@code null} if none
   * @param supplied files the caller supplied, matched by the SHA-256 the OVA computes
   * @param pinned the pinned artifacts
   * @param allowance the evaluation's allowance
   * @param requestId the request id, {@code null} for none
   * @return the verified bytes and the record, or the limit that ended the resolution
   * @throws RuntimeException the trust policy source's or the allowance's failure
   */
  public ResolveResult resolve(
      @Nullable String organisation,
      List<byte[]> supplied,
      PinnedArtifacts pinned,
      Allowance allowance,
      @Nullable String requestId) {
    return resolve(organisation, supplied, pinned, allowance, requestId, null);
  }

  /**
   * Resolves every pinned artifact as {@link #resolve(String, List, PinnedArtifacts, Allowance,
   * String)}, with a deadline set by the caller: a build shares one deadline between its discovery
   * and the resolution (PROJ-11, AC-19).
   *
   * @param organisation the caller's organisation, for the trust policy; {@code null} if none
   * @param supplied files the caller supplied, matched by the SHA-256 the OVA computes
   * @param pinned the pinned artifacts
   * @param allowance the evaluation's allowance
   * @param requestId the request id, {@code null} for none
   * @param deadlineAt when the resolution ends with {@code RESOURCE_LIMIT}; {@code null} for {@code
   *     OVA_RESOLVE_DEADLINE} from now
   * @return the verified bytes and the record, or the limit that ended the resolution
   * @throws RuntimeException the trust policy source's or the allowance's failure
   */
  public ResolveResult resolve(
      @Nullable String organisation,
      List<byte[]> supplied,
      PinnedArtifacts pinned,
      Allowance allowance,
      @Nullable String requestId,
      @Nullable Instant deadlineAt) {
    Instant deadline = deadlineAt == null ? clock.instant().plus(settings.deadline()) : deadlineAt;
    SuppliedFiles files = new SuppliedFiles(supplied);
    List<Key> order = new ArrayList<>();
    order.add(new Key(Role.PROFILE, pinned.profile()));
    order.add(new Key(Role.TRUST_POLICY, pinned.trustPolicy()));
    for (ArtifactRef report : pinned.reports()) {
      order.add(new Key(Role.REPORT, report));
    }
    Set<Task> tasks = new LinkedHashSet<>();
    for (Key key : order) {
      tasks.add(key.task());
    }

    Semaphore evaluationPermits = new Semaphore(FETCHES_PER_EVALUATION, true);
    TotalGuard guard = new TotalGuard(allowance, maxTotalBytes + RESERVE_SLACK);
    ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    try {
      CompletionService<Walk> completion = new ExecutorCompletionService<>(executor);
      for (Task task : tasks) {
        completion.submit(
            LogContext.with(
                requestId,
                () -> walk(task, organisation, files, evaluationPermits, guard, requestId)));
      }
      Map<Task, Walk> walks = new HashMap<>();
      Map<ArtifactRef, byte[]> resolved = new LinkedHashMap<>();
      long total = 0;
      while (walks.size() < tasks.size()) {
        if (!clock.instant().isBefore(deadline)) {
          return new ResolveResult.ResourceLimit(ResolveResult.Limit.DEADLINE);
        }
        Future<Walk> done = completion.poll(POLL_MILLIS, TimeUnit.MILLISECONDS);
        if (done == null) {
          continue;
        }
        Walk walk = result(done);
        walks.put(walk.task(), walk);
        byte[] bytes = walk.bytes();
        if (bytes != null) {
          if (resolved.putIfAbsent(walk.task().ref(), bytes) == null) {
            total += bytes.length;
            if (!walk.counted()) {
              guard.held(bytes.length);
            }
            if (total > maxTotalBytes) {
              return new ResolveResult.ResourceLimit(ResolveResult.Limit.TOTAL_BYTES);
            }
          } else if (walk.counted()) {
            guard.give(bytes.length);
          }
        }
      }
      if (!clock.instant().isBefore(deadline)) {
        return new ResolveResult.ResourceLimit(ResolveResult.Limit.DEADLINE);
      }
      return completed(order, walks, files, resolved);
    } catch (TotalGuard.Exceeded e) {
      return new ResolveResult.ResourceLimit(ResolveResult.Limit.TOTAL_BYTES);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return new ResolveResult.ResourceLimit(ResolveResult.Limit.DEADLINE);
    } finally {
      // cancels open fetches; their late answers are never read
      executor.shutdownNow();
    }
  }

  /**
   * Resolves one profile by itself, before a request exists (PROJ-11, AC-10): the cache, the OFC,
   * the mirrors and the {@code id} location, as for a profile a request pins. The bytes it returns
   * stay taken from the allowance; the caller gives them back.
   *
   * @param ref the profile
   * @param allowance the build's allowance
   * @param requestId the request id, {@code null} for none
   * @param deadline when the lookup ends unfinished
   * @return the verified bytes, or every source asked and its answer, or the deadline passed
   * @throws RuntimeException the allowance's failure
   */
  public Single resolveProfile(
      ArtifactRef ref, Allowance allowance, @Nullable String requestId, Instant deadline) {
    Task task = new Task(false, ref);
    SuppliedFiles none = new SuppliedFiles(List.of());
    Semaphore evaluationPermits = new Semaphore(FETCHES_PER_EVALUATION, true);
    TotalGuard guard = new TotalGuard(allowance, maxTotalBytes + RESERVE_SLACK);
    ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    try {
      Future<Walk> future =
          executor.submit(
              LogContext.with(
                  requestId, () -> walk(task, null, none, evaluationPermits, guard, requestId)));
      while (true) {
        if (!clock.instant().isBefore(deadline)) {
          return new Single.DeadlinePassed();
        }
        Walk walk;
        try {
          walk = future.get(POLL_MILLIS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
          continue;
        } catch (ExecutionException e) {
          if (e.getCause() instanceof RuntimeException runtime) {
            throw runtime;
          }
          if (e.getCause() instanceof Error error) {
            throw error;
          }
          throw new IllegalStateException("resolution failed", e.getCause());
        }
        byte[] bytes = walk.bytes();
        if (bytes == null) {
          return new Single.Missing(walk.asked());
        }
        if (!walk.counted()) {
          guard.held(bytes.length);
        }
        return new Single.Resolved(bytes);
      }
    } catch (TotalGuard.Exceeded e) {
      return new Single.Missing(List.of(new AskedSource(OFC, new Answer.TooLarge())));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return new Single.DeadlinePassed();
    } finally {
      executor.shutdownNow();
    }
  }

  /** The end of {@link #resolveProfile}. */
  public sealed interface Single {
    /**
     * The verified bytes.
     *
     * @param bytes the bytes
     */
    // the bytes are handed on unchanged
    @SuppressWarnings("ArrayRecordComponent")
    record Resolved(byte[] bytes) implements Single {}

    /**
     * No source had the bytes.
     *
     * @param asked every source asked, in order, with its answer
     */
    record Missing(List<AskedSource> asked) implements Single {
      /** Copies the list. */
      public Missing {
        asked = List.copyOf(asked);
      }
    }

    /** The deadline passed first. */
    record DeadlinePassed() implements Single {}
  }

  private static Walk result(Future<Walk> done) {
    try {
      return done.get();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("interrupted", e);
    } catch (ExecutionException e) {
      if (e.getCause() instanceof RuntimeException runtime) {
        throw runtime;
      }
      if (e.getCause() instanceof Error error) {
        throw error;
      }
      throw new IllegalStateException("resolution failed", e.getCause());
    }
  }

  private static ResolveResult completed(
      List<Key> order, Map<Task, Walk> walks, SuppliedFiles files, Map<ArtifactRef, byte[]> bytes) {
    List<RecordEntry> entries = new ArrayList<>();
    Set<Digest> used = new HashSet<>();
    for (Key key : order) {
      Walk walk = Objects.requireNonNull(walks.get(key.task()));
      entries.add(new RecordEntry(key.role(), key.ref(), walk.asked(), walk.outcome()));
      if (walk.outcome() instanceof Outcome.Resolved r && r.source().equals(SUPPLIED)) {
        used.add(key.ref().digest());
      }
    }
    List<UnusedFile> unused = new ArrayList<>();
    for (SuppliedFile file : files.files) {
      if (file.oversized() || !used.contains(file.digest())) {
        unused.add(new UnusedFile(file.digest(), file.size()));
      }
    }
    return new ResolveResult.Completed(
        new ResolutionRecord(entries, unused), new ResolvedArtifacts(bytes));
  }

  private Walk walk(
      Task task,
      @Nullable String organisation,
      SuppliedFiles files,
      Semaphore evaluationPermits,
      Allowance allowance,
      @Nullable String requestId)
      throws InterruptedException {
    ArtifactRef ref = task.ref();
    List<AskedSource> asked = new ArrayList<>();
    if (task.trustPolicy()) {
      if (policies != null) {
        Optional<byte[]> stored = policies.find(organisation, ref);
        if (stored.isPresent() && matches(ref, stored.get())) {
          allowance.take(stored.get().length);
          metrics.artifactResolution(CoreMetrics.STORE, RESOLVED);
          return Walk.resolved(task, asked, POLICY_STORE, false, stored.get(), true);
        }
        asked.add(answered(POLICY_STORE, new Answer.NotFound()));
      }
      return Walk.missing(task, asked);
    }

    if (!files.files.isEmpty()) {
      Optional<byte[]> file = files.usable(ref.digest());
      if (file.isPresent()) {
        metrics.artifactResolution(CoreMetrics.SUPPLIED, RESOLVED);
        return Walk.resolved(task, asked, SUPPLIED, false, file.get(), false);
      }
      asked.add(
          answered(
              SUPPLIED,
              files.oversized(ref.digest()) ? new Answer.TooLarge() : new Answer.NotFound()));
    }

    Optional<ArtifactCache.Hit> hit = cache.get(ref.digest());
    if (hit.isPresent()) {
      allowance.take(hit.get().bytes().length);
      metrics.artifactResolution(CoreMetrics.CACHE, RESOLVED);
      return Walk.resolved(task, asked, hit.get().source(), true, hit.get().bytes(), true);
    }

    Fetcher network = fetcher;
    if (network == null) {
      return Walk.missing(task, asked);
    }
    boolean byDigest = ref.digest().algorithm().equals(Digest.SHA_256);
    List<Source> sources = new ArrayList<>();
    FetchLocation ofc = settings.ofc();
    if (ofc != null && byDigest) {
      sources.add(new Source(OFC, ofc.artifact(ref.digest().value()), true));
    }
    for (int i = 0; i < settings.mirrors().size() && byDigest; i++) {
      sources.add(
          new Source(
              MIRROR + (i + 1), settings.mirrors().get(i).artifact(ref.digest().value()), false));
    }
    for (FetchLocation prefix : settings.idPrefixes()) {
      Optional<FetchLocation> location;
      try {
        location = prefix.under(ref.id(), rules);
      } catch (IllegalArgumentException e) {
        asked.add(answered(ID_LOCATION, new Answer.Unavailable("refused")));
        break;
      }
      if (location.isPresent()) {
        sources.add(new Source(ID_LOCATION, location.get(), false));
        break;
      }
    }

    for (Source source : sources) {
      if (Thread.currentThread().isInterrupted()) {
        throw new InterruptedException("resolution cancelled");
      }
      Fetched fetched = fetch(network, source, ref, evaluationPermits, allowance, requestId);
      byte[] bytes = fetched.bytes();
      if (bytes != null) {
        cache.put(ref.digest(), bytes, source.name());
        metrics.artifactResolution(metricSource(source.name()), RESOLVED);
        return Walk.resolved(task, asked, source.name(), false, bytes, true);
      }
      asked.add(answered(source.name(), Objects.requireNonNull(fetched.answer())));
    }
    return Walk.missing(task, asked);
  }

  private Fetched fetch(
      Fetcher network,
      Source source,
      ArtifactRef ref,
      Semaphore evaluationPermits,
      Allowance allowance,
      @Nullable String requestId)
      throws InterruptedException {
    evaluationPermits.acquire();
    try {
      instancePermits.acquire();
      try {
        long start = System.nanoTime();
        // AC-9: only the OFC gets the request id; mirrors and id locations are third parties
        FetchResult result =
            network.get(source.location(), ACCEPT, allowance, source.ofc() ? requestId : null);
        Fetched fetched = fetched(result, source, ref);
        if (fetched.bytes() == null && result instanceof FetchResult.Fetched unused) {
          allowance.give(unused.body().length);
        }
        long nanos = System.nanoTime() - start;
        metrics.artifactFetch(metricSource(source.name()), nanos);
        Answer answer = fetched.answer();
        // AC-13: the artifact or a not-found answer at DEBUG, every other failure at WARN
        // a fetch cancelled with its evaluation (the caller left) is no failure of the source
        Level level =
            answer == null
                    || answer instanceof Answer.NotFound
                    || answer instanceof Answer.Deleted
                    || Thread.currentThread().isInterrupted()
                ? Level.DEBUG
                : Level.WARN;
        LoggingEventBuilder event =
            LOG.atLevel(level)
                .setMessage("artifact.fetch")
                .addKeyValue("source", source.name())
                .addKeyValue("scheme", source.location().scheme())
                .addKeyValue("host", source.location().host())
                .addKeyValue("path", source.location().path())
                .addKeyValue("answer", answer == null ? RESOLVED : answer.name());
        if (answer instanceof Answer.Unavailable unavailable) {
          event = event.addKeyValue("cause", unavailable.cause());
        }
        event.addKeyValue("durationMs", nanos / 1_000_000).log();
        return fetched;
      } finally {
        instancePermits.release();
      }
    } finally {
      evaluationPermits.release();
    }
  }

  private static Fetched fetched(FetchResult result, Source source, ArtifactRef ref) {
    return switch (result) {
      case FetchResult.Fetched ok when ok.status() != 200 ->
          Fetched.answer(new Answer.Unavailable("status " + ok.status()));
      case FetchResult.Fetched ok -> {
        byte[] body = ok.body();
        yield matches(ref, body)
            ? new Fetched(body, null)
            : Fetched.answer(new Answer.OtherBytes());
      }
      case FetchResult.Failed failed -> Fetched.answer(answer(failed, source.ofc()));
    };
  }

  private static Answer answer(FetchResult.Failed failed, boolean ofc) {
    return switch (failed.failure()) {
      case HTTP_STATUS ->
          switch (failed.status()) {
            case 404 -> new Answer.NotFound();
            case 410 -> ofc ? deleted(failed.errorBody()) : new Answer.NotFound();
            default -> new Answer.Unavailable("status " + failed.status());
          };
      case REDIRECT -> new Answer.Unavailable("status " + failed.status());
      case TOO_LARGE -> new Answer.TooLarge();
      case TIMEOUT -> new Answer.Unavailable("timeout");
      case URL_REFUSED, ADDRESS_REFUSED -> new Answer.Unavailable("refused");
      case UNRESOLVABLE, CONNECT_FAILED, TLS_FAILED, MALFORMED_RESPONSE ->
          new Answer.Unavailable("connection");
    };
  }

  /** The OFC's {@code 410}: deletion details only when both are well-formed (AC-11). */
  static Answer.Deleted deleted(byte[] body) {
    if (body.length == 0) {
      return new Answer.Deleted(null, null);
    }
    var parsed = OffJson.parse(body);
    if (!parsed.isValid() || !(parsed.value() instanceof JsonObject problem)) {
      return new Answer.Deleted(null, null);
    }
    String deletedAt = string(problem, "deletedAt");
    String reason = string(problem, "reason");
    if (deletedAt == null || reason == null || !isRfc3339(deletedAt) || !isReason(reason)) {
      return new Answer.Deleted(null, null);
    }
    return new Answer.Deleted(deletedAt, reason);
  }

  private static @Nullable String string(JsonObject object, String name) {
    Optional<JsonValue> value = object.get(name);
    return value.isPresent() && value.get() instanceof JsonString s ? s.value() : null;
  }

  static boolean isRfc3339(String value) {
    if (!RFC_3339.matcher(value).matches()) {
      return false;
    }
    try {
      OffsetDateTime.parse(value.toUpperCase(Locale.ROOT));
      return true;
    } catch (DateTimeParseException e) {
      return false;
    }
  }

  /** 1 to 64 printable characters: no control characters, no unassigned code points. */
  static boolean isReason(String value) {
    int count = value.codePointCount(0, value.length());
    return count >= 1
        && count <= 64
        && value
            .codePoints()
            .allMatch(c ->
                !Character.isISOControl(c)
                    && Character.isDefined(c)
                    && Character.getType(c) != Character.SURROGATE);
  }

  /** Records a source's answer and reports it to the metrics. */
  private AskedSource answered(String source, Answer answer) {
    metrics.artifactResolution(metricSource(source), answer.name());
    return new AskedSource(source, answer);
  }

  /** The metric's source for a source of the resolution record: mirrors count together. */
  static String metricSource(String source) {
    return switch (source) {
      case SUPPLIED -> CoreMetrics.SUPPLIED;
      case POLICY_STORE -> CoreMetrics.STORE;
      case OFC -> CoreMetrics.OFC;
      case ID_LOCATION -> CoreMetrics.ID;
      default -> source.startsWith(MIRROR) ? CoreMetrics.MIRROR : CoreMetrics.CACHE;
    };
  }

  private static boolean matches(ArtifactRef ref, byte[] bytes) {
    return bytes.length <= MAX_ARTIFACT_BYTES && Digests.sha256(bytes).equals(ref.digest());
  }

  /** A pinned artifact in request order. */
  private record Key(Role role, ArtifactRef ref) {
    Task task() {
      return new Task(role == Role.TRUST_POLICY, ref);
    }
  }

  /** One walk through the sources; identical refs share it (EC-1). */
  private record Task(boolean trustPolicy, ArtifactRef ref) {}

  /** A network source for one artifact. */
  private record Source(String name, FetchLocation location, boolean ofc) {}

  /** The end of one walk. */
  // the bytes are only passed on inside this class
  @SuppressWarnings("ArrayRecordComponent")
  private record Walk(
      Task task,
      List<AskedSource> asked,
      Outcome outcome,
      byte @Nullable [] bytes,
      boolean counted) {
    static Walk resolved(
        Task task,
        List<AskedSource> asked,
        String source,
        boolean fromCache,
        byte[] bytes,
        boolean counted) {
      return new Walk(
          task, List.copyOf(asked), new Outcome.Resolved(source, fromCache), bytes, counted);
    }

    static Walk missing(Task task, List<AskedSource> asked) {
      return new Walk(task, List.copyOf(asked), new Outcome.Missing(), null, false);
    }
  }

  /** The answer of one fetch: verified bytes, or why not. */
  // the bytes are only passed on inside this class
  @SuppressWarnings("ArrayRecordComponent")
  private record Fetched(byte @Nullable [] bytes, @Nullable Answer answer) {
    static Fetched answer(Answer answer) {
      return new Fetched(null, answer);
    }
  }

  /** A supplied file with its digest. */
  // the bytes are only passed on inside this class
  @SuppressWarnings("ArrayRecordComponent")
  private record SuppliedFile(Digest digest, long size, byte[] bytes) {
    boolean oversized() {
      return size > MAX_ARTIFACT_BYTES;
    }
  }

  /** The supplied files, by the digest the OVA computes. */
  private static final class SuppliedFiles {
    private final List<SuppliedFile> files = new ArrayList<>();
    private final Map<Digest, byte[]> usable = new HashMap<>();
    private final Set<Digest> oversized = new HashSet<>();

    SuppliedFiles(List<byte[]> supplied) {
      for (byte[] bytes : supplied) {
        SuppliedFile file = new SuppliedFile(Digests.sha256(bytes), bytes.length, bytes);
        files.add(file);
        if (file.oversized()) {
          oversized.add(file.digest());
        } else {
          usable.putIfAbsent(file.digest(), file.bytes());
        }
      }
    }

    Optional<byte[]> usable(Digest digest) {
      return Optional.ofNullable(usable.get(digest));
    }

    boolean oversized(Digest digest) {
      return oversized.contains(digest);
    }
  }
}
