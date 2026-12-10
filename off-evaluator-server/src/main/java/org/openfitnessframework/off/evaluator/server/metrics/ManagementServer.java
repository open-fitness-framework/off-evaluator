package org.openfitnessframework.off.evaluator.server.metrics;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.prometheus.metrics.expositionformats.PrometheusTextFormatWriter;
import io.prometheus.metrics.model.registry.PrometheusRegistry;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The management port (PROJ-13, AC-16): {@code GET /metrics} in the Prometheus text format on the
 * JDK's HTTP server, every other path {@code 404}. One thread; no authentication, the combined
 * deployment keeps the port internal.
 */
public final class ManagementServer implements AutoCloseable {

  /** The path of the metrics. */
  public static final String PATH = "/metrics";

  private final HttpServer server;
  private final ExecutorService executor;

  private ManagementServer(HttpServer server, ExecutorService executor) {
    this.server = server;
    this.executor = executor;
  }

  /**
   * Binds the port and starts serving.
   *
   * @param port the port, {@code 0} for any free port
   * @param registry the metrics
   * @return the running server
   * @throws IOException if the port cannot be bound, e.g. because it is in use
   */
  public static ManagementServer start(int port, PrometheusRegistry registry) throws IOException {
    HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
    PrometheusTextFormatWriter writer = PrometheusTextFormatWriter.create();
    server.createContext("/", exchange -> handle(exchange, registry, writer));
    ExecutorService executor =
        Executors.newSingleThreadExecutor(r -> {
          Thread thread = new Thread(r, "ova-metrics");
          thread.setDaemon(true);
          return thread;
        });
    server.setExecutor(executor);
    server.start();
    return new ManagementServer(server, executor);
  }

  private static void handle(
      HttpExchange exchange, PrometheusRegistry registry, PrometheusTextFormatWriter writer)
      throws IOException {
    try (exchange) {
      exchange.getRequestBody().readAllBytes();
      boolean metrics =
          exchange.getRequestURI().getRawPath().equals(PATH)
              && exchange.getRequestMethod().equals("GET");
      if (!metrics) {
        exchange.sendResponseHeaders(404, -1);
        return;
      }
      ByteArrayOutputStream body = new ByteArrayOutputStream();
      writer.write(body, registry.scrape());
      exchange.getResponseHeaders().set("Content-Type", writer.getContentType());
      exchange.getResponseHeaders().set("Cache-Control", "no-store");
      exchange.sendResponseHeaders(200, body.size());
      try (OutputStream out = exchange.getResponseBody()) {
        body.writeTo(out);
      }
    }
  }

  /**
   * The bound port.
   *
   * @return the port
   */
  public int port() {
    return server.getAddress().getPort();
  }

  @Override
  public void close() {
    server.stop(0);
    executor.shutdownNow();
  }
}
