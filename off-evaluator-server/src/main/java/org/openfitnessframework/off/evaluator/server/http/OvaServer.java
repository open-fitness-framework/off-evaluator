package org.openfitnessframework.off.evaluator.server.http;

import io.javalin.Javalin;
import io.javalin.http.HttpStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The OVA's HTTP API. Public endpoints: {@code /livez} (the process runs), {@code /readyz}
 * (critical dependencies answer) and {@code /openapi.json}; bodies of the probes carry no details.
 * {@code /health} needs the health token ({@link HealthApi}). The signed-in API under {@code /v1/}
 * comes from {@link SignedInApi}.
 */
public final class OvaServer {

  static final String JSON = "application/json";
  static final String UP = "{\"status\":\"up\"}";
  static final String DOWN = "{\"status\":\"down\"}";

  /** Largest request header block; a token may have a header of 8 KiB, base64url-encoded. */
  static final int REQUEST_HEADER_BYTES = 32 * 1024;

  private static final Logger LOG = LoggerFactory.getLogger(OvaServer.class);

  private OvaServer() {}

  /**
   * Creates the server without a gateway: every signed-in endpoint answers {@code 503
   * GATEWAY_NOT_CONFIGURED}.
   *
   * @param port TCP port, {@code 0} for any free port
   * @param readiness check behind {@code /readyz}
   * @param openApiJson the OpenAPI document as JSON
   * @return the configured server
   */
  public static Javalin create(int port, ReadinessCheck readiness, byte[] openApiJson) {
    return create(
        port, readiness, openApiJson, new SignedInApi(null, null, ProblemCatalogue.load()));
  }

  /**
   * Creates the server without starting it.
   *
   * @param port TCP port, {@code 0} for any free port
   * @param readiness check behind {@code /readyz}
   * @param openApiJson the OpenAPI document as JSON
   * @param api the signed-in API
   * @return the configured server
   */
  public static Javalin create(
      int port, ReadinessCheck readiness, byte[] openApiJson, SignedInApi api) {
    return create(
        port, HealthApi.readinessOnly(readiness, ProblemCatalogue.load()), openApiJson, api);
  }

  /**
   * Creates the server without starting it.
   *
   * @param port TCP port, {@code 0} for any free port
   * @param health {@code /livez}, {@code /readyz} and {@code /health}
   * @param openApiJson the OpenAPI document as JSON
   * @param api the signed-in API
   * @return the configured server
   */
  public static Javalin create(int port, HealthApi health, byte[] openApiJson, SignedInApi api) {
    return create(port, health, openApiJson, api, RequestObservation.plain());
  }

  /**
   * Creates the server with request ids, the access log and the HTTP metrics (PROJ-13).
   *
   * @param port TCP port, {@code 0} for any free port
   * @param health {@code /livez}, {@code /readyz} and {@code /health}
   * @param openApiJson the OpenAPI document as JSON
   * @param api the signed-in API
   * @param observation request ids, {@code http.request} and the HTTP metrics
   * @return the configured server
   */
  public static Javalin create(
      int port,
      HealthApi health,
      byte[] openApiJson,
      SignedInApi api,
      RequestObservation observation) {
    byte[] document = openApiJson.clone();
    return Javalin.create(config -> {
      config.routes.before(observation::begin);
      config.requestLogger.http((ctx, millis) -> observation.end(ctx));
      config.startup.showJavalinBanner = false;
      config.startup.showOldJavalinVersionWarning = false;
      config.concurrency.useVirtualThreads = true;
      config.jetty.port = port;
      config.jetty.modifyHttpConfiguration(http -> http.setRequestHeaderSize(REQUEST_HEADER_BYTES));
      health.register(config.routes);
      config.routes.get(
          "/openapi.json", ctx -> ctx.status(HttpStatus.OK).contentType(JSON).result(document));
      api.register(config.routes, observation.metrics());
      config.routes.exception(
          Exception.class,
          (e, ctx) -> {
            // AC-7: class and frames only; messages can quote request or policy content
            LOG.atError()
                .setMessage("http.unexpected-error")
                .addKeyValue("method", ctx.method().name())
                .addKeyValue("route", RequestObservation.route(ctx))
                .setCause(e)
                .log();
            api.internalError(ctx);
          });
    });
  }
}
