package org.openfitnessframework.off.evaluator.e2e;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.jspecify.annotations.Nullable;

/**
 * A stand-in for the OFC on the CI runner: answers {@code /ofc/readyz} with 200 and serves the
 * artifacts put into it at {@code /ofc/artifacts/sha256/<hex>} (PROJ-6's OFC layout). The OVA in
 * {@code deploy/compose.test.yml} has {@code OVA_OFC_BASE_URL=http://e2e-ofc.test:18444/ofc/} (with
 * a path prefix) and reaches it through Docker's {@code host-gateway}. Stopping it makes the OFC
 * unreachable until the next {@link #get()}.
 */
final class E2eOfc {

  private static final int CHUNK = 64 * 1024;
  private static final Map<String, byte[]> ARTIFACTS = new ConcurrentHashMap<>();
  private static @Nullable E2eOfc instance;

  private final HttpServer server;
  private final ExecutorService executor = Executors.newCachedThreadPool();

  private E2eOfc() {
    String bind = Objects.requireNonNullElse(System.getenv("E2E_OFC_BIND"), "0.0.0.0");
    int port = Integer.parseInt(Objects.requireNonNullElse(System.getenv("E2E_OFC_PORT"), "18444"));
    byte[] body = "{\"status\":\"up\"}".getBytes(StandardCharsets.UTF_8);
    try {
      server = HttpServer.create(new InetSocketAddress(bind, port), 64);
      server.createContext(
          "/ofc/readyz",
          exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
          });
      server.createContext("/ofc/artifacts/sha256/", E2eOfc::artifact);
      // the issuer directory (PROJ-8): the stand-in lists no issuer
      byte[] noIssuers = "{\"items\":[]}".getBytes(StandardCharsets.UTF_8);
      server.createContext(
          "/ofc/v1/issuers",
          exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, noIssuers.length);
            exchange.getResponseBody().write(noIssuers);
            exchange.close();
          });
      server.setExecutor(executor);
      server.start();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static void artifact(HttpExchange exchange) throws IOException {
    try (exchange) {
      String path = exchange.getRequestURI().getRawPath();
      byte[] bytes = ARTIFACTS.get(path.substring(path.lastIndexOf('/') + 1));
      if (bytes == null) {
        exchange.sendResponseHeaders(404, -1);
        return;
      }
      exchange.getResponseHeaders().add("Content-Type", "application/octet-stream");
      exchange.sendResponseHeaders(200, bytes.length);
      OutputStream out = exchange.getResponseBody();
      for (int at = 0; at < bytes.length; at += CHUNK) {
        out.write(bytes, at, Math.min(CHUNK, bytes.length - at));
      }
    }
  }

  /** The stand-in, started on first use and again after {@link #stop()}. */
  static synchronized E2eOfc get() {
    if (instance == null) {
      instance = new E2eOfc();
    }
    return instance;
  }

  /**
   * Serves the bytes at their SHA-256 from now on.
   *
   * @param bytes the artifact
   * @return the lower-case hex SHA-256
   */
  static String put(byte[] bytes) {
    String hex = sha256(bytes);
    ARTIFACTS.put(hex, bytes);
    get();
    return hex;
  }

  static String sha256(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Stops answering: connections to the port are refused until the next {@link #get()}. */
  void stop() {
    synchronized (E2eOfc.class) {
      server.stop(0);
      executor.shutdownNow();
      if (instance == this) {
        instance = null;
      }
    }
  }
}
