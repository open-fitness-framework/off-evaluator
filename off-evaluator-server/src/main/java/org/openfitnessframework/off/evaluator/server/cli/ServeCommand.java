package org.openfitnessframework.off.evaluator.server.cli;

import io.javalin.Javalin;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.Evaluator;
import org.openfitnessframework.off.evaluator.db.DatabaseSettings;
import org.openfitnessframework.off.evaluator.definition.SupportedSet;
import org.openfitnessframework.off.evaluator.evaluate.ByteBudget;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationService;
import org.openfitnessframework.off.evaluator.evaluate.StorePolicyAuthority;
import org.openfitnessframework.off.evaluator.fetch.FetchLocation;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;
import org.openfitnessframework.off.evaluator.fetch.Fetcher;
import org.openfitnessframework.off.evaluator.fetch.HostResolver;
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
import org.openfitnessframework.off.evaluator.server.config.ResolveConfiguration;
import org.openfitnessframework.off.evaluator.server.gateway.GatewayKeys;
import org.openfitnessframework.off.evaluator.server.gateway.GatewaySettings;
import org.openfitnessframework.off.evaluator.server.gateway.TokenVerifier;
import org.openfitnessframework.off.evaluator.server.health.DatabaseComponent;
import org.openfitnessframework.off.evaluator.server.health.GatewayJwksComponent;
import org.openfitnessframework.off.evaluator.server.health.HealthChecks;
import org.openfitnessframework.off.evaluator.server.health.HealthComponent;
import org.openfitnessframework.off.evaluator.server.health.OfcComponent;
import org.openfitnessframework.off.evaluator.server.http.DatabaseReadiness;
import org.openfitnessframework.off.evaluator.server.http.DraftApi;
import org.openfitnessframework.off.evaluator.server.http.EvaluationApi;
import org.openfitnessframework.off.evaluator.server.http.HealthApi;
import org.openfitnessframework.off.evaluator.server.http.OpenApiDocument;
import org.openfitnessframework.off.evaluator.server.http.OvaServer;
import org.openfitnessframework.off.evaluator.server.http.ProblemCatalogue;
import org.openfitnessframework.off.evaluator.server.http.SignedInApi;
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
          + " for /health HEALTH_TOKEN_FILE (HEALTH_TOKEN is refused).",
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
    this.environment = environment;
    this.clock = clock;
    this.uuids = uuids;
  }

  @Override
  public Integer call() throws InterruptedException {
    CommandLine commandLine = Objects.requireNonNull(spec).commandLine();
    DatabaseSettings database;
    FetchRules fetchRules;
    Optional<GatewaySettings> gateway;
    ResolverSettings resolverSettings;
    HealthSettings healthSettings;
    EvaluationConfiguration.Settings evaluationSettings;
    try {
      healthSettings =
          HealthConfiguration.fromEnvironment(
              environment, warning -> commandLine.getErr().println("ova serve: " + warning));
      database = DatabaseConfiguration.fromEnvironment(environment);
      fetchRules = FetchConfiguration.fromEnvironment(environment);
      gateway = GatewayConfiguration.fromEnvironment(environment, fetchRules);
      resolverSettings = ResolveConfiguration.fromEnvironment(environment, fetchRules);
      evaluationSettings = EvaluationConfiguration.fromEnvironment(environment);
    } catch (ConfigurationException e) {
      commandLine.getErr().println("ova serve: " + e.getMessage());
      return Ova.INVALID;
    }
    DatabaseReadiness pool = new DatabaseReadiness(database);
    PolicyStore store = new PolicyStore(pool.dataSource(), clock, UUID::randomUUID);
    resolver =
        new Resolver(
            resolverSettings,
            fetchRules,
            HostResolver.SYSTEM,
            new StoreTrustPolicies(store),
            clock,
            evaluationSettings.maxTotalBytes());
    EvaluationService evaluations =
        new EvaluationService(
            Objects.requireNonNull(resolver),
            new StorePolicyAuthority(store),
            evaluationSettings.definitions(),
            new Evaluator(evaluationSettings.evaluatorId(), healthSettings.version()),
            clock,
            uuids);
    EvaluationApi evaluationApi =
        new EvaluationApi(
            evaluations,
            new ByteBudget(evaluationSettings.memoryBytes(), ByteBudget.DEFAULT_MAX_WAIT),
            evaluationSettings.maxBodyBytes());
    SupportedSet definitions = evaluationSettings.definitions();
    commandLine
        .getErr()
        .println(
            "ova serve: "
                + definitions.size()
                + " supported assertion definitions, "
                + definitions.pluginCount()
                + " with the built-in plug-in"
                + (definitions.size() == 0 ? "; no assertion definition is supported" : ""));
    GatewayKeys keys = null;
    TokenVerifier verifier = null;
    List<HealthComponent> components = new ArrayList<>();
    components.add(new DatabaseComponent(pool.dataSource()));
    if (gateway.isPresent()) {
      GatewaySettings settings = gateway.get();
      keys =
          new GatewayKeys(
              settings.jwksUrl(), settings.jwksMaxAge(), new Fetcher(fetchRules), clock);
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
                              definitions))))
              .start();
    } catch (RuntimeException e) {
      checks.close();
      pool.close();
      commandLine.getErr().println("ova serve: could not start on port " + port);
      return Ova.FAILED;
    }
    server = app;
    readiness = pool;
    health = checks;
    if (keys != null) {
      // the first fetch runs in the background; the start never waits for it
      keys.start();
      gatewayKeys = keys;
    }
    Runtime.getRuntime().addShutdownHook(new Thread(this::stop, "ova-shutdown"));
    commandLine
        .getErr()
        .println(
            "ova serve: listening on port "
                + app.port()
                + (keys == null
                    ? "; no gateway configured, signed-in endpoints answer 503"
                    : "; gateway sign-in on"));
    stopped.await();
    return 0;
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
      app.stop();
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
  }
}
