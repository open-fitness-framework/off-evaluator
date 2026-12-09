package org.openfitnessframework.off.evaluator.e2e;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * A stand-in for the OFC on the CI runner: answers {@code /ofc/readyz} with 200. The OVA in {@code
 * deploy/compose.test.yml} has {@code OVA_OFC_BASE_URL=http://e2e-ofc.test:18444/ofc/} (with a path
 * prefix) and reaches it through Docker's {@code host-gateway}. Stopping it makes the OFC
 * unreachable.
 */
final class E2eOfc {

  private static @Nullable E2eOfc instance;

  private final HttpServer server;

  private E2eOfc() {
    String bind = Objects.requireNonNullElse(System.getenv("E2E_OFC_BIND"), "0.0.0.0");
    int port = Integer.parseInt(Objects.requireNonNullElse(System.getenv("E2E_OFC_PORT"), "18444"));
    byte[] body = "{\"status\":\"up\"}".getBytes(StandardCharsets.UTF_8);
    try {
      server = HttpServer.create(new InetSocketAddress(bind, port), 0);
      server.createContext(
          "/ofc/readyz",
          exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
          });
      server.start();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** The stand-in, started on first use. */
  static synchronized E2eOfc get() {
    if (instance == null) {
      instance = new E2eOfc();
    }
    return instance;
  }

  /** Stops answering: connections to the port are refused from now on. */
  void stop() {
    server.stop(0);
  }
}
