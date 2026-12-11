package org.openfitnessframework.off.evaluator.server.metrics;

import io.prometheus.metrics.core.metrics.Counter;
import io.prometheus.metrics.core.metrics.GaugeWithCallback;
import io.prometheus.metrics.core.metrics.Histogram;
import io.prometheus.metrics.core.metrics.Info;
import io.prometheus.metrics.instrumentation.jvm.JvmMetrics;
import io.prometheus.metrics.model.registry.PrometheusRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.evaluator.observe.CoreMetrics;

/**
 * The OVA's metrics (PROJ-13, AC-18) on a registry of their own, served on the management port.
 * Every label value comes from a fixed set or the build (AC-19): route templates, methods,
 * statuses, problem and error codes, decision values, sources, results, actions, states, query
 * names. Never an organisation, {@code sub}, id, digest, URL or host. Thread-safe.
 */
public final class OvaMetrics implements CoreMetrics {

  /** Label value when there is no problem code, or no result. */
  public static final String NONE_VALUE = "none";

  /** Buckets in seconds for request, evaluation and fetch durations (up to the 2 min deadline). */
  static final double[] SECONDS = {
    0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10, 30, 60, 120
  };

  /** Buckets in seconds for database queries. */
  static final double[] QUERY_SECONDS = {0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 1, 5};

  /** Buckets in bytes for resolved bytes per evaluation: 1 KiB to 256 MiB. */
  static final double[] BYTES = {
    1024, 16 * 1024, 64 * 1024, 256 * 1024, 1 << 20, 4 << 20, 16 << 20, 64 << 20, 256 << 20
  };

  private final PrometheusRegistry registry = new PrometheusRegistry();
  private final Counter httpRequests;
  private final Histogram httpDuration;
  private final Counter evaluations;
  private final Counter evaluationErrors;
  private final Histogram evaluationDuration;
  private final Histogram resolvedBytes;
  private final Counter admissions;
  private final Counter resolutions;
  private final Histogram fetchDuration;
  private final Counter jwksFetches;
  private final Counter policyChanges;
  private final Counter policyDrafts;
  private final Counter draftFetches;
  private final Histogram queryDuration;
  private final Counter discoverySearches;
  private final Counter openTrustPolicies;
  private final Counter openTrustIssuers;

  /**
   * Creates the metrics with the build's version and commit in {@code ova_build_info}.
   *
   * @param version the image's version
   * @param commit the image's commit
   */
  public OvaMetrics(String version, String commit) {
    httpRequests =
        Counter.builder()
            .name("ova_http_requests_total")
            .help("HTTP requests by route template, method, status and problem code")
            .labelNames("route", "method", "status", "code")
            .register(registry);
    httpDuration =
        Histogram.builder()
            .name("ova_http_request_duration_seconds")
            .help("Duration of HTTP requests by route template and method")
            .labelNames("route", "method")
            .classicOnly()
            .classicUpperBounds(SECONDS)
            .register(registry);
    evaluations =
        Counter.builder()
            .name("ova_evaluations_total")
            .help("Decisions by kind, trust, evaluation status and result")
            .labelNames("kind", "trust", "status", "result")
            .register(registry);
    evaluationErrors =
        Counter.builder()
            .name("ova_evaluation_errors_total")
            .help("Distinct error codes of decisions, one count per decision and code")
            .labelNames("code")
            .register(registry);
    evaluationDuration =
        Histogram.builder()
            .name("ova_evaluation_duration_seconds")
            .help("Duration of evaluations that ended with a decision, by kind and trust")
            .labelNames("kind", "trust")
            .classicOnly()
            .classicUpperBounds(SECONDS)
            .register(registry);
    resolvedBytes =
        Histogram.builder()
            .name("ova_evaluation_resolved_bytes")
            .help("Bytes of resolved artifacts per decision")
            .classicOnly()
            .classicUpperBounds(BYTES)
            .register(registry);
    admissions =
        Counter.builder()
            .name("ova_evaluation_admissions_total")
            .help("Evaluations admitted by the byte budget at once, after waiting, or refused")
            .labelNames("result")
            .register(registry);
    resolutions =
        Counter.builder()
            .name("ova_artifact_resolutions_total")
            .help("Answers of the resolver's sources per artifact, by source and result")
            .labelNames("source", "result")
            .register(registry);
    fetchDuration =
        Histogram.builder()
            .name("ova_artifact_fetch_duration_seconds")
            .help("Duration of artifact fetches by source")
            .labelNames("source")
            .classicOnly()
            .classicUpperBounds(SECONDS)
            .register(registry);
    jwksFetches =
        Counter.builder()
            .name("ova_gateway_jwks_fetches_total")
            .help("Fetches of the gateway JWKS by result")
            .labelNames("result")
            .register(registry);
    policyChanges =
        Counter.builder()
            .name("ova_policy_changes_total")
            .help("Policy changes with an accepted token, by action, result and problem code")
            .labelNames("action", "result", "code")
            .register(registry);
    policyDrafts =
        Counter.builder()
            .name("ova_policy_drafts_total")
            .help("Policy drafts by result and problem code")
            .labelNames("result", "code")
            .register(registry);
    draftFetches =
        Counter.builder()
            .name("ova_draft_fetches_total")
            .help("Fetches of policy drafts by source and result")
            .labelNames("source", "result")
            .register(registry);
    discoverySearches =
        Counter.builder()
            .name("ova_discovery_searches_total")
            .help("Search pages a build asked the OFC for, by target and result")
            .labelNames("target", "result")
            .register(registry);
    openTrustPolicies =
        Counter.builder()
            .name("ova_open_trust_policies_total")
            .help("Open-trust builds by what became of the generated policy")
            .labelNames("result")
            .register(registry);
    openTrustIssuers =
        Counter.builder()
            .name("ova_open_trust_issuers_total")
            .help("Issuers considered by open-trust builds, trusted or left out")
            .labelNames("outcome")
            .register(registry);
    queryDuration =
        Histogram.builder()
            .name("ova_db_query_duration_seconds")
            .help("Duration of policy store queries by query name")
            .labelNames("query")
            .classicOnly()
            .classicUpperBounds(QUERY_SECONDS)
            .register(registry);
    Info.builder()
        .name("ova_build_info")
        .help("The OVA's build")
        .labelNames("version", "commit")
        .register(registry)
        .addLabelValues(version, commit);
  }

  /**
   * The registry, for the management server and tests.
   *
   * @return the registry
   */
  public PrometheusRegistry registry() {
    return registry;
  }

  /** Adds the standard JVM and process metrics, e.g. {@code process_resident_memory_bytes}. */
  public void registerJvm() {
    JvmMetrics.builder().register(registry);
  }

  // --- HTTP ------------------------------------------------------------------------------------

  /**
   * One HTTP request ended.
   *
   * @param route the route template, or the fixed value for unmatched paths
   * @param method the method
   * @param status the status
   * @param code the problem code, {@code null} for none
   * @param nanos how long it took
   */
  public void httpRequest(
      String route, String method, int status, @Nullable String code, long nanos) {
    httpRequests
        .labelValues(route, method, Integer.toString(status), code == null ? NONE_VALUE : code)
        .inc();
    httpDuration.labelValues(route, method).observe(seconds(nanos));
  }

  // --- evaluations -----------------------------------------------------------------------------

  /**
   * One evaluation ended with a decision.
   *
   * @param kind {@code supplied} or {@code built}
   * @param trust {@code curated} or {@code open} (PROJ-12)
   * @param status the decision's {@code evaluationStatus}
   * @param result the decision's result, {@code null} for none
   * @param errorCodes the decision's distinct error codes
   * @param bytes the resolved bytes
   * @param nanos how long it took
   */
  public void decision(
      String kind,
      String trust,
      String status,
      @Nullable String result,
      Collection<String> errorCodes,
      long bytes,
      long nanos) {
    evaluations.labelValues(kind, trust, status, result == null ? NONE_VALUE : result).inc();
    for (String code : new LinkedHashSet<>(errorCodes)) {
      evaluationErrors.labelValues(code).inc();
    }
    evaluationDuration.labelValues(kind, trust).observe(seconds(nanos));
    resolvedBytes.observe((double) bytes);
  }

  /**
   * Reads the byte budget when scraped: {@code in_use} and {@code limit}.
   *
   * @param inUse bytes held now
   * @param limit the capacity
   */
  public void budget(LongSupplier inUse, long limit) {
    GaugeWithCallback.builder()
        .name("ova_evaluation_memory_bytes")
        .help("Bytes held by running evaluations, and the instance's limit")
        .labelNames("state")
        .callback(callback -> {
          callback.call((double) inUse.getAsLong(), "in_use");
          callback.call((double) limit, "limit");
        })
        .register(registry);
  }

  @Override
  public void admission(String result) {
    admissions.labelValues(result).inc();
  }

  // --- resolver --------------------------------------------------------------------------------

  @Override
  public void artifactResolution(String source, String result) {
    resolutions.labelValues(source, result).inc();
  }

  @Override
  public void artifactFetch(String source, long nanos) {
    fetchDuration.labelValues(source).observe(seconds(nanos));
  }

  /**
   * Reads the artifact cache's size when scraped.
   *
   * @param bytes the bytes it holds
   */
  public void cache(LongSupplier bytes) {
    GaugeWithCallback.builder()
        .name("ova_fetch_cache_bytes")
        .help("Bytes held by the artifact cache")
        .callback(callback -> callback.call((double) bytes.getAsLong()))
        .register(registry);
  }

  // --- gateway ---------------------------------------------------------------------------------

  /**
   * One fetch of the gateway JWKS ended.
   *
   * @param result {@code fetched}, {@code failed} or {@code refused}
   */
  public void jwksFetch(String result) {
    jwksFetches.labelValues(result).inc();
  }

  /**
   * Reads the age of the cached gateway JWKS when scraped; absent while there is none.
   *
   * @param fetchedAt when the cached copy was fetched
   * @param clock the clock
   */
  public void jwksAge(Supplier<Optional<Instant>> fetchedAt, Clock clock) {
    GaugeWithCallback.builder()
        .name("ova_gateway_jwks_age_seconds")
        .help("Age of the cached gateway JWKS")
        .callback(callback ->
            fetchedAt
                .get()
                .ifPresent(
                    at -> callback.call(seconds(Duration.between(at, clock.instant()).toNanos()))))
        .register(registry);
  }

  // --- policies --------------------------------------------------------------------------------

  /**
   * A publish or retire with an accepted token ended.
   *
   * @param action {@code published} or {@code retired}
   * @param result {@code changed}, {@code unchanged} or {@code refused}
   * @param code the problem code, {@code null} for none
   */
  public void policyChange(String action, String result, @Nullable String code) {
    policyChanges.labelValues(action, result, code == null ? NONE_VALUE : code).inc();
  }

  /**
   * A policy draft ended.
   *
   * @param result {@code drafted} or {@code refused}
   * @param code the problem code, {@code null} for none
   */
  public void policyDraft(String result, @Nullable String code) {
    policyDrafts.labelValues(result, code == null ? NONE_VALUE : code).inc();
  }

  @Override
  public void draftFetch(String source, String result) {
    draftFetches.labelValues(source, result).inc();
  }

  // --- request building ------------------------------------------------------------------------

  @Override
  public void discoverySearch(String target, String result) {
    discoverySearches.labelValues(target, result).inc();
  }

  @Override
  public void openTrust(String policy, int trusted, int leftOut) {
    openTrustPolicies.labelValues(policy).inc();
    openTrustIssuers.labelValues("trusted").inc(trusted);
    openTrustIssuers.labelValues("left_out").inc(leftOut);
  }

  // --- database and definitions ----------------------------------------------------------------

  /**
   * Reads the connection pool when scraped.
   *
   * @param pool the pool's state, empty while it has none
   */
  public void pool(Supplier<Optional<PoolState>> pool) {
    GaugeWithCallback.builder()
        .name("ova_db_pool_connections")
        .help("Connections of the policy store's pool by state")
        .labelNames("state")
        .callback(callback ->
            pool.get()
                .ifPresent(state -> {
                  callback.call(state.active(), "active");
                  callback.call(state.idle(), "idle");
                  callback.call(state.pending(), "pending");
                }))
        .register(registry);
  }

  /**
   * The state of a connection pool.
   *
   * @param active connections in use
   * @param idle connections waiting to be used
   * @param pending threads waiting for a connection
   */
  public record PoolState(int active, int idle, int pending) {}

  @Override
  public void query(String name, long nanos) {
    queryDuration.labelValues(name).observe(seconds(nanos));
  }

  /**
   * The number of supported definitions read from {@code OVA_DEFINITIONS_DIR}.
   *
   * @param count the number
   */
  public void definitions(int count) {
    GaugeWithCallback.builder()
        .name("ova_definitions_supported")
        .help("Supported definitions read from OVA_DEFINITIONS_DIR")
        .callback(callback -> callback.call(count))
        .register(registry);
  }

  private static double seconds(long nanos) {
    return nanos / 1e9;
  }
}
