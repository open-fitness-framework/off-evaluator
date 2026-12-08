package org.openfitnessframework.off.evaluator.server.http;

import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;

/**
 * The OVA's HTTP API. Public endpoints so far: {@code /livez} (the process runs), {@code /readyz}
 * (critical dependencies answer) and {@code /openapi.json}. Bodies of the probes carry no details.
 */
public final class OvaServer {

  static final String JSON = "application/json";
  static final String UP = "{\"status\":\"up\"}";
  static final String DOWN = "{\"status\":\"down\"}";

  private OvaServer() {}

  /**
   * Creates the server without starting it.
   *
   * @param port TCP port, {@code 0} for any free port
   * @param readiness check behind {@code /readyz}
   * @param openApiJson the OpenAPI document as JSON
   * @return the configured server
   */
  public static Javalin create(int port, ReadinessCheck readiness, byte[] openApiJson) {
    byte[] document = openApiJson.clone();
    return Javalin.create(config -> {
      config.startup.showJavalinBanner = false;
      config.startup.showOldJavalinVersionWarning = false;
      config.concurrency.useVirtualThreads = true;
      config.jetty.port = port;
      config.routes.get("/livez", ctx -> probe(ctx, true));
      config.routes.get("/readyz", ctx -> probe(ctx, readiness.isReady()));
      config.routes.get(
          "/openapi.json", ctx -> ctx.status(HttpStatus.OK).contentType(JSON).result(document));
    });
  }

  private static void probe(Context ctx, boolean up) {
    ctx.header("Cache-Control", "no-store")
        .status(up ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE)
        .contentType(JSON)
        .result(up ? UP : DOWN);
  }
}
