package org.openfitnessframework.off.evaluator.server.http;

import io.javalin.http.Context;
import io.javalin.router.Endpoint;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.evaluator.observe.RequestId;
import org.openfitnessframework.off.evaluator.server.metrics.OvaMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.slf4j.event.Level;
import org.slf4j.spi.LoggingEventBuilder;

/**
 * The request id and the access log of every request (PROJ-13, AC-8, AC-10): before a request, the
 * caller's {@code X-Request-Id} is taken over if it follows the rule, otherwise one is generated;
 * it goes into the log context and the response. After the request, {@code http.request} is logged
 * with the route template (never the path or a query string) and the HTTP metrics are counted.
 */
public final class RequestObservation {

  /** The route of a request no route matches (EC-3). */
  public static final String UNMATCHED = "unmatched";

  /** Request attribute with the request id. */
  static final String REQUEST_ID = "ova.requestId";

  private static final String START = "ova.start";
  private static final Logger LOG = LoggerFactory.getLogger(RequestObservation.class);

  private final Supplier<UUID> ids;
  private final @Nullable OvaMetrics metrics;

  /**
   * Creates the observation.
   *
   * @param ids generates request ids
   * @param metrics the metrics, {@code null} for none
   */
  public RequestObservation(Supplier<UUID> ids, @Nullable OvaMetrics metrics) {
    this.ids = Objects.requireNonNull(ids, "ids");
    this.metrics = metrics;
  }

  /** Without metrics and with random request ids. */
  static RequestObservation plain() {
    return new RequestObservation(UUID::randomUUID, null);
  }

  /**
   * The metrics.
   *
   * @return the metrics, {@code null} for none
   */
  @Nullable OvaMetrics metrics() {
    return metrics;
  }

  /** Before every request: the request id. */
  void begin(Context ctx) {
    ctx.attribute(START, System.nanoTime());
    String given = ctx.header(RequestId.HEADER);
    String id = RequestId.isValid(given) ? Objects.requireNonNull(given) : ids.get().toString();
    ctx.attribute(REQUEST_ID, id);
    ctx.header(RequestId.HEADER, id);
    MDC.put(RequestId.LOG_KEY, id);
  }

  /** After every request: {@code http.request} and the HTTP metrics. */
  void end(Context ctx) {
    try {
      Long start = ctx.attribute(START);
      long nanos = start == null ? 0 : System.nanoTime() - start;
      String route = route(ctx);
      String method = ctx.method().name();
      int status = ctx.statusCode();
      String code = ctx.attribute(Responses.PROBLEM_ATTRIBUTE);
      LoggingEventBuilder event =
          LOG.atLevel(signedIn(route) ? Level.INFO : Level.DEBUG)
              .setMessage("http.request")
              .addKeyValue("method", method)
              .addKeyValue("route", route)
              .addKeyValue("status", status);
      if (code != null) {
        event = event.addKeyValue("code", code);
      }
      event.addKeyValue("durationMs", nanos / 1_000_000).log();
      OvaMetrics m = metrics;
      if (m != null) {
        m.httpRequest(route, method, status, code, nanos);
      }
    } finally {
      MDC.remove(RequestId.LOG_KEY);
    }
  }

  /**
   * The request id of a request.
   *
   * @param ctx the request
   * @return the request id, {@code null} outside {@link #begin}
   */
  static @Nullable String requestId(Context ctx) {
    return ctx.attribute(REQUEST_ID);
  }

  /** The route template the request matched, or {@link #UNMATCHED}. */
  static String route(Context ctx) {
    Endpoint endpoint = ctx.endpoints().matchedHttpEndpoint();
    if (endpoint == null || endpoint.path.isEmpty() || endpoint.path.equals("*")) {
      return UNMATCHED;
    }
    return endpoint.path;
  }

  /**
   * Tells whether a route is signed in: logged at {@code INFO}; every other route at {@code DEBUG}.
   */
  static boolean signedIn(String route) {
    return route.startsWith("/v1/") && !route.equals("/v1/definitions/supported");
  }
}
