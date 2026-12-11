package org.openfitnessframework.off.evaluator.e2e;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.jspecify.annotations.Nullable;

/**
 * A stand-in for the OFC on the CI runner: answers {@code /ofc/readyz} with 200, serves the
 * artifacts put into it at {@code /ofc/artifacts/sha256/<hex>} (PROJ-6's OFC layout), and lists
 * reports by asset at {@code /ofc/v1/reports} and profiles by purpose at {@code /ofc/v1/profiles}
 * in pages with a cursor, as the OFC's search does (PROJ-11). The OVA in {@code
 * deploy/compose.test.yml} has {@code OVA_OFC_BASE_URL=http://e2e-ofc.test:18444/ofc/} (with a path
 * prefix) and reaches it through Docker's {@code host-gateway}. Stopping it makes the OFC
 * unreachable until the next {@link #get()}.
 */
final class E2eOfc {

  private static final int CHUNK = 64 * 1024;
  private static final Map<String, byte[]> ARTIFACTS = new ConcurrentHashMap<>();
  private static final Map<String, List<String>> REPORTS = new ConcurrentHashMap<>();
  private static final Map<String, List<String>> PROFILES = new ConcurrentHashMap<>();
  private static final int DEFAULT_LIMIT = 100;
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
      server.createContext(
          "/ofc/v1/reports", exchange -> list(exchange, "/ofc/v1/reports", "assetId", REPORTS));
      server.createContext(
          "/ofc/v1/profiles", exchange -> list(exchange, "/ofc/v1/profiles", "purpose", PROFILES));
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

  /** Answers one page of the items listed under the query parameter's value. */
  private static void list(
      HttpExchange exchange, String path, String key, Map<String, List<String>> listings)
      throws IOException {
    try (exchange) {
      Map<String, String> query = query(exchange.getRequestURI().getRawQuery());
      String value = query.getOrDefault(key, "");
      List<String> items = listings.getOrDefault(value, List.of());
      int limit = Integer.parseInt(query.getOrDefault("limit", String.valueOf(DEFAULT_LIMIT)));
      int from = Integer.parseInt(query.getOrDefault("cursor", "0"));
      int to = Math.min(items.size(), from + limit);
      StringBuilder page = new StringBuilder("{\"items\":[");
      page.append(String.join(",", items.subList(Math.min(from, items.size()), to)));
      page.append(']');
      if (to < items.size()) {
        page.append(",\"next\":\"")
            .append(path)
            .append('?')
            .append(key)
            .append('=')
            .append(URLEncoder.encode(value, StandardCharsets.UTF_8))
            .append("&limit=")
            .append(limit)
            .append("&cursor=")
            .append(to)
            .append('"');
      }
      page.append('}');
      byte[] bytes = page.toString().getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().add("Content-Type", "application/json");
      exchange.sendResponseHeaders(200, bytes.length);
      exchange.getResponseBody().write(bytes);
    }
  }

  private static Map<String, String> query(@Nullable String raw) {
    Map<String, String> parameters = new HashMap<>();
    if (raw != null) {
      for (String pair : raw.split("&", -1)) {
        int equals = pair.indexOf('=');
        if (equals > 0) {
          parameters.put(
              URLDecoder.decode(pair.substring(0, equals), StandardCharsets.UTF_8),
              URLDecoder.decode(pair.substring(equals + 1), StandardCharsets.UTF_8));
        }
      }
    }
    return parameters;
  }

  /**
   * Serves the report and lists it for the asset with its root-relative {@code href}.
   *
   * @param assetId the asset it is listed for
   * @param jws the report
   * @param validFrom its {@code validFrom}
   * @return the lower-case hex SHA-256
   */
  static String listReport(String assetId, byte[] jws, String validFrom) {
    return listReport(assetId, jws, validFrom, E2eAppendix.ISSUER);
  }

  /**
   * Serves the report and lists it for the asset under the given {@code issuer} (PROJ-12).
   *
   * @param assetId the asset it is listed for
   * @param jws the report
   * @param validFrom its {@code validFrom}
   * @param issuer the {@code issuer} of the listing
   * @return the lower-case hex SHA-256
   */
  static String listReport(String assetId, byte[] jws, String validFrom, String issuer) {
    String hex = put(jws);
    REPORTS
        .computeIfAbsent(assetId, k -> new CopyOnWriteArrayList<>())
        .add(
            "{\"id\":\"https://validator.example/reports/listed\",\"digest\":{\"algorithm\":"
                + "\"sha-256\",\"value\":\""
                + hex
                + "\"},\"href\":\"/artifacts/sha256/"
                + hex
                + "\",\"issuer\":\""
                + issuer
                + "\",\"kid\":\"k\","
                + "\"equivocation\":false,\"validFrom\":\""
                + validFrom
                + "\"}");
    return hex;
  }

  /**
   * Serves the profile and lists it for the purpose.
   *
   * @param purpose the purpose it is listed for
   * @param id its {@code id}
   * @param version its {@code version}
   * @param bytes the profile
   */
  static void listProfile(String purpose, String id, String version, byte[] bytes) {
    String hex = put(bytes);
    PROFILES
        .computeIfAbsent(purpose, k -> new CopyOnWriteArrayList<>())
        .add(
            "{\"id\":\""
                + id
                + "\",\"version\":\""
                + version
                + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
                + hex
                + "\"},\"href\":\"/artifacts/sha256/"
                + hex
                + "\",\"name\":\"n\",\"purpose\":{\"id\":\""
                + purpose
                + "\"},\"definitions\":[]}");
  }

  /** Forgets every listed report and profile; the artifacts stay. */
  static void clearListings() {
    REPORTS.clear();
    PROFILES.clear();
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
