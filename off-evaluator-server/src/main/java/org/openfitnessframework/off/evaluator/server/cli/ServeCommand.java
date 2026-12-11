package org.openfitnessframework.off.evaluator.server.cli;

import io.javalin.Javalin;
import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.Evaluator;
import org.openfitnessframework.off.evaluator.build.BuildPolicies;
import org.openfitnessframework.off.evaluator.build.OfcDiscovery;
import org.openfitnessframework.off.evaluator.build.OpenTrustPolicies;
import org.openfitnessframework.off.evaluator.build.RequestBuilder;
import org.openfitnessframework.off.evaluator.db.DatabaseSettings;
import org.openfitnessframework.off.evaluator.definition.SupportedSet;
import org.openfitnessframework.off.evaluator.evaluate.ByteBudget;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationService;
import org.openfitnessframework.off.evaluator.evaluate.StorePolicyAuthority;
import org.openfitnessframework.off.evaluator.fetch.FetchLocation;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;
import org.openfitnessframework.off.evaluator.fetch.Fetcher;
import org.openfitnessframework.off.evaluator.fetch.HostResolver;
import org.openfitnessframework.off.evaluator.policy.OpenTrust;
import org.openfitnessframework.off.evaluator.policy.PolicyDrafts;
import org.openfitnessframework.off.evaluator.policy.PolicyStore;
import org.openfitnessframework.off.evaluator.resolve.Resolver;
import org.openfitnessframework.off.evaluator.resolve.ResolverSettings;
import org.openfitnessframework.off.evaluator.resolve.StoreTrustPolicies;
import org.openfitnessframework.off.evaluator.server.config.ConfigurationException;
import org.openfitnessframework.off.evaluator.server.config.DatabaseConfiguration;
import org.openfitnessframework.off.evaluator.server.config.EvaluationConfiguration;
import org.openfitnessframework.off.evaluator.server.config.FetchConfiguration;
import org.openfitnessframework.off.evaluator.server.config.GatewayConfiguration;
import org.openfitnessframework.off.evaluator.server.config.HealthConfiguration;
import org.openfitnessframework.off.evaluator.server.config.HealthSettings;
import org.openfitnessframework.off.evaluator.server.config.MetricsConfiguration;
import org.openfitnessframework.off.evaluator.server.config.ResolveConfiguration;
import org.openfitnessframework.off.evaluator.server.gateway.GatewayKeys;
import org.openfitnessframework.off.evaluator.server.gateway.GatewaySettings;
import org.openfitnessframework.off.evaluator.server.gateway.TokenVerifier;
import org.openfitnessframework.off.evaluator.server.health.DatabaseComponent;
import org.openfitnessframework.off.evaluator.server.health.GatewayJwksComponent;
import org.openfitnessframework.off.evaluator.server.health.HealthChecks;
import org.openfitnessframework.off.evaluator.server.health.HealthComponent;
import org.openfitnessframework.off.evaluator.server.health.OfcComponent;
import org.openfitnessframework.off.evaluator.server.http.BuildApi;
import org.openfitnessframework.off.evaluator.server.http.DatabaseReadiness;
import org.openfitnessframework.off.evaluator.server.http.DraftApi;
import org.openfitnessframework.off.evaluator.server.http.EvaluationApi;
import org.openfitnessframework.off.evaluator.server.http.HealthApi;
import org.openfitnessframework.off.evaluator.server.http.OpenApiDocument;
import org.openfitnessframework.off.evaluator.server.http.OvaServer;
import org.openfitnessframework.off.evaluator.server.http.ProblemCatalogue;
import org.openfitnessframework.off.evaluator.server.http.RequestObservation;
import org.openfitnessframework.off.evaluator.server.http.SignedInApi;
import org.openfitnessframework.off.evaluator.server.metrics.ManagementServer;
import org.openfitnessframework.off.evaluator.server.metrics.OvaMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/** {@code ova serve}: run the HTTP API until the process is stopped. Never migrates. */
@Command(
    name = "serve",
    mixinStandardHelpOptions = true,
    description = {
      "Run the HTTP API until the process is stopped. Does not migrate the database.",
      "Reads OVA_DATABASE_URL, OVA_DATABASE_USER and OVA_DATABASE_PASSWORD_FILE;"
          + " for sign-in OVA_GATEWAY_ISSUER, OVA_GATEWAY_AUDIENCE and OVA_GATEWAY_JWKS_URL"
          + " (all or none), the other OVA_GATEWAY_* and OVA_FETCH_* settings,"
          + " OVA_OFC_BASE_URL and OVA_RESOLVE_DEADLINE;"
          + " for evaluations OVA_DEFINITIONS_DIR, OVA_EVALUATOR_ID,"
          + " OVA_EVALUATION_MAX_BODY_BYTES, OVA_EVALUATION_MEMORY_BYTES and"
          + " OVA_EVALUATION_MAX_TOTAL_BYTES;"
          + " for /health HEALTH_TOKEN_FILE (HEALTH_TOKEN is refused);"
          + " OVA_LOG_LEVEL; for metrics OVA_METRICS_ENABLED and OVA_METRICS_PORT.",
      "Writes one JSON object per line on stdout.",
      "Example: ova serve --port 8080"
    },
    exitCodeListHeading = "%nExit codes:%n",
    exitCodeList = {
      "0:Stopped by a signal.",
      "1:The server could not start.",
      "2:Invalid configuration."
    })
final class ServeCommand implements Callable<Integer> {

  private final Map<String, String> environment;
  private final Clock clock;
  private final Supplier<UUID> uuids;
  private final CountDownLatch stopped = new CountDownLatch(1);
  private volatile @Nullable Javalin server;
  private volatile @Nullable DatabaseReadiness readiness;
  private volatile @Nullable GatewayKeys gatewayKeys;
  private volatile @Nullable HealthChecks health;
  private volatile @Nullable Resolver resolver;
  private volatile @Nullable ManagementServer management;
  private final Runnable afterStop;

  private static final Logger LOG = LoggerFactory.getLogger(ServeCommand.class);

  @CommandLine.Spec CommandLine.Model.@Nullable CommandSpec spec;

  @Option(
      names = "--port",
      description = "Listen on this TCP port (default: ${DEFAULT-VALUE}).",
      defaultValue = "8080")
  int port = 8080;

  ServeCommand(Map<String, String> environment) {
    this(environment, Clock.systemUTC());
  }

  ServeCommand(Map<String, String> environment, Clock clock) {
    this(environment, clock, UUID::randomUUID);
  }

  ServeCommand(Map<String, String> environment, Clock clock, Supplier<UUID> uuids) {
    this(environment, clock, uuids, () -> {});
  }

  /**
   * Creates the command.
   *
   * @param environment the environment
   * @param clock the clock
   * @param uuids decision ids
   * @param afterStop runs at the end of the shutdown, e.g. to write the log lines still queued
   */
  ServeCommand(
      Map<String, String> environment, Clock clock, Supplier<UUID> uuids, Runnable afterStop) {
    this.afterStop = afterStop;
    this.environment = environment;
    this.clock = clock;
    this.uuids = uuids;
  }

  @Override
  public Integer call() throws InterruptedException {
    DatabaseSettings database;
    FetchRules fetchRules;
    Optional<GatewaySettings> gateway;
    ResolverSettings resolverSettings;
    HealthSettings healthSettings;
    EvaluationConfiguration.Settings evaluationSettings;
    OptionalInt metricsPort;
    try {
      healthSettings = HealthConfiguration.fromEnvironment(environment, CommandEvents::warning);
      database = DatabaseConfiguration.fromEnvironment(environment);
      fetchRules = FetchConfiguration.fromEnvironment(environment);
      gateway = GatewayConfiguration.fromEnvironment(environment, fetchRules);
      resolverSettings = ResolveConfiguration.fromEnvironment(environment, fetchRules);
      evaluationSettings = EvaluationConfiguration.fromEnvironment(environment);
      metricsPort = MetricsConfiguration.fromEnvironment(environment, port);
    } catch (ConfigurationException e) {
      CommandEvents.invalid("serve", Objects.requireNonNullElse(e.getMessage(), ""));
      return Ova.INVALID;
    }
    OvaMetrics metrics = new OvaMetrics(healthSettings.version(), healthSettings.commit());
    ManagementServer managementServer = null;
    if (metricsPort.isPresent()) {
      // AC-17: bound before anything else starts, so that a busy port stops the start
      try {
        managementServer = ManagementServer.start(metricsPort.getAsInt(), metrics.registry());
      } catch (IOException e) {
        startFailed(MetricsConfiguration.PORT, metricsPort.getAsInt());
        return Ova.FAILED;
      }
      metrics.registerJvm();
    }
    DatabaseReadiness pool = new DatabaseReadiness(database);
    PolicyStore store = new PolicyStore(pool.dataSource(), clock, UUID::randomUUID, metrics);
    resolver =
        new Resolver(
            resolverSettings,
            fetchRules,
            HostResolver.SYSTEM,
            new StoreTrustPolicies(store),
            clock,
            evaluationSettings.maxTotalBytes(),
            metrics);
    EvaluationService evaluations =
        new EvaluationService(
            Objects.requireNonNull(resolver),
            new StorePolicyAuthority(store),
            evaluationSettings.definitions(),
            new Evaluator(evaluationSettings.evaluatorId(), healthSettings.version()),
            clock,
            uuids);
    ByteBudget budget =
        new ByteBudget(evaluationSettings.memoryBytes(), ByteBudget.DEFAULT_MAX_WAIT, metrics);
    EvaluationApi evaluationApi =
        new EvaluationApi(evaluations, budget, evaluationSettings.maxBodyBytes(), metrics);
    FetchLocation ofcBase = resolverSettings.ofc();
    BuildApi buildApi =
        new BuildApi(
            new RequestBuilder(
                evaluations,
                Objects.requireNonNull(resolver),
                BuildPolicies.store(store),
                ofcBase == null
                    ? null
                    : new OfcDiscovery(
                        ofcBase,
                        fetchRules,
                        HostResolver.SYSTEM,
                        resolverSettings.fetchTimeout(),
                        clock,
                        metrics),
                clock,
                new OpenTrust(fetchRules, HostResolver.SYSTEM),
                OpenTrustPolicies.store(store),
                metrics),
            budget,
            clock,
            uuids,
            metrics);
    SupportedSet definitions = evaluationSettings.definitions();
    Resolver started = Objects.requireNonNull(resolver);
    metrics.budget(budget::used, budget.capacity());
    metrics.cache(started::cacheBytes);
    metrics.pool(pool::poolState);
    metrics.definitions(definitions.size());
    GatewayKeys keys = null;
    TokenVerifier verifier = null;
    List<HealthComponent> components = new ArrayList<>();
    components.add(new DatabaseComponent(pool.dataSource()));
    if (gateway.isPresent()) {
      GatewaySettings settings = gateway.get();
      keys =
          new GatewayKeys(
              settings.jwksUrl(),
              settings.jwksMaxAge(),
              new Fetcher(fetchRules),
              clock,
              metrics::jwksFetch);
      metrics.jwksAge(keys::fetchedAt, clock);
      verifier = new TokenVerifier(settings, keys, clock);
      components.add(new GatewayJwksComponent(keys::hasUsableCopy));
    }
    FetchLocation ofc = resolverSettings.ofc();
    if (ofc != null) {
      components.add(
          new OfcComponent(ofc, fetchRules, HostResolver.SYSTEM, resolverSettings.fetchTimeout()));
    }
    HealthChecks checks = new HealthChecks(components);
    ProblemCatalogue catalogue = ProblemCatalogue.load();
    Javalin app;
    try {
      app =
          OvaServer.create(
                  port,
                  new HealthApi(checks::ready, checks::report, healthSettings, catalogue),
                  OpenApiDocument.loadAsJson(),
                  new SignedInApi(
                      verifier,
                      store,
                      catalogue,
                      evaluationApi,
                      new DraftApi(
                          new PolicyDrafts(
                              PolicyDrafts.Store.of(store),
                              fetchRules,
                              HostResolver.SYSTEM,
                              resolverSettings.ofc(),
                              definitions,
                              metrics),
                          metrics),
                      buildApi),
                  new RequestObservation(UUID::randomUUID, metrics))
              .start();
    } catch (RuntimeException e) {
      checks.close();
      pool.close();
      if (managementServer != null) {
        managementServer.close();
      }
      startFailed(null, port);
      return Ova.FAILED;
    }
    management = managementServer;
    server = app;
    readiness = pool;
    health = checks;
    if (keys != null) {
      // the first fetch runs in the background; the start never waits for it
      keys.start();
      gatewayKeys = keys;
    }
    Runtime.getRuntime().addShutdownHook(new Thread(this::stop, "ova-shutdown"));
    LOG.atInfo()
        .setMessage("serve.started")
        .addKeyValue("version", healthSettings.version())
        .addKeyValue("commit", healthSettings.commit())
        .addKeyValue("apiPort", app.port())
        .addKeyValue("metricsPort", managementServer == null ? null : managementServer.port())
        .addKeyValue("definitions", definitions.size())
        .addKeyValue("pluginDefinitions", definitions.pluginCount())
        .addKeyValue("gateway", keys != null)
        .log();
    stopped.await();
    return 0;
  }

  /**
   * {@code serve.start-failed}: a port cannot be bound (AC-1, AC-17).
   *
   * @param setting {@code OVA_METRICS_PORT} for the management port, {@code null} for the API port
   *     ({@code --port})
   * @param boundPort the port
   */
  private static void startFailed(@Nullable String setting, int boundPort) {
    LOG.atError()
        .setMessage("serve.start-failed")
        .addKeyValue("reason", "port-unavailable")
        .addKeyValue("listener", setting == null ? "api" : "management")
        .addKeyValue("setting", setting == null ? "--port" : setting)
        .addKeyValue("port", boundPort)
        .log();
  }

  /** Port of the management server, once started; for tests. */
  int metricsPort() {
    ManagementServer m = management;
    return m == null ? -1 : m.port();
  }

  /** Port the server listens on, once started; for tests. */
  int boundPort() {
    Javalin app = server;
    return app == null ? -1 : app.port();
  }

  /** The resolver, once started; for tests and the evaluation endpoint. */
  @Nullable Resolver resolver() {
    return resolver;
  }

  /** Stops the server, the JWKS refresh and the pool; lets {@link #call()} return. */
  void stop() {
    Javalin app = server;
    if (app != null) {
      LOG.atInfo().setMessage("serve.stopping").log();
      app.stop();
    }
    ManagementServer m = management;
    if (m != null) {
      m.close();
    }
    GatewayKeys keys = gatewayKeys;
    if (keys != null) {
      keys.close();
    }
    HealthChecks checks = health;
    if (checks != null) {
      checks.close();
    }
    DatabaseReadiness pool = readiness;
    if (pool != null) {
      pool.close();
    }
    stopped.countDown();
    if (app != null) {
      afterStop.run();
    }
  }
}
