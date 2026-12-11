package org.openfitnessframework.off.evaluator.build;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.canon.Digests;

/**
 * An in-process stub of the OFC under the path prefix {@code /ofc/} on 127.0.0.1 (PROJ-11, AC-36):
 * lists profiles by purpose and reports by asset in pages with a cursor, serves artifacts by
 * digest, and can be told to answer a target with something else. Records every request target and
 * its {@code X-Request-Id}.
 */
final class StubOfc implements AutoCloseable {

  /** A listed report. */
  record Item(
      String digest,
      String href,
      String validFrom,
      @Nullable String withdrawnAt,
      @Nullable String issuer) {
    Item(String digest, String href, String validFrom, @Nullable String withdrawnAt) {
      this(digest, href, validFrom, withdrawnAt, "https://validator.example/issuer");
    }
  }

  /** A listed profile. */
  record Profile(String id, String version, String digest) {}

  private final HttpServer server;
  private final Map<String, byte[]> artifacts = new ConcurrentHashMap<>();
  private final Map<String, Canned> overrides = new ConcurrentHashMap<>();
  final List<Item> reports = new CopyOnWriteArrayList<>();
  final List<Profile> profiles = new CopyOnWriteArrayList<>();
  final List<String> targets = new CopyOnWriteArrayList<>();
  final Map<String, String> requestIds = new ConcurrentHashMap<>();
  volatile int pageSize = 1000;
  volatile @Nullable Runnable onRequest;

  /** A canned answer for one path (without query) or full target. */
  @SuppressWarnings("ArrayRecordComponent")
  record Canned(int status, byte[] body, Map<String, String> headers) {
    static Canned of(int status, String body) {
      return new Canned(
          status,
          body.getBytes(StandardCharsets.UTF_8),
          Map.of("Content-Type", "application/json"));
    }
  }

  StubOfc() throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 200);
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext("/", this::handle);
    server.start();
  }

  /** {@code http://ofc.test:<port>/ofc/}. */
  String base() {
    return "http://ofc.test:" + server.getAddress().getPort() + "/ofc/";
  }

  /** Serves the bytes at their digest and returns the lower-case hex. */
  String put(byte[] bytes) {
    String hex = Digests.sha256(bytes).value();
    artifacts.put(hex, bytes);
    return hex;
  }

  /** Lists a report with its root-relative href, as the OFC does. */
  String listReport(byte[] bytes, String validFrom, @Nullable String withdrawnAt) {
    String hex = put(bytes);
    reports.add(new Item(hex, "/artifacts/sha256/" + hex, validFrom, withdrawnAt));
    return hex;
  }

  /** Lists a report with the issuer the OFC lists for it; {@code null} lists none (PROJ-12). */
  String listReport(byte[] bytes, String validFrom, @Nullable String issuer, boolean withIssuer) {
    String hex = put(bytes);
    reports.add(
        new Item(hex, "/artifacts/sha256/" + hex, validFrom, null, withIssuer ? issuer : null));
    return hex;
  }

  void override(String target, Canned answer) {
    overrides.put(target, answer);
  }

  void remove(String hex) {
    artifacts.remove(hex);
  }

  void stop() {
    server.stop(0);
  }

  @Override
  public void close() {
    server.stop(0);
  }

  private void handle(HttpExchange exchange) throws IOException {
    try (exchange) {
      String path = exchange.getRequestURI().getRawPath();
      String query = exchange.getRequestURI().getRawQuery();
      String target = query == null ? path : path + "?" + query;
      targets.add(target);
      String id = exchange.getRequestHeaders().getFirst("X-Request-Id");
      requestIds.put(target, id == null ? "" : id);
      Runnable hook = onRequest;
      if (hook != null) {
        hook.run();
      }
      Canned override = overrides.getOrDefault(target, overrides.get(path));
      if (override != null) {
        send(exchange, override.status(), override.body(), override.headers());
        return;
      }
      if (path.startsWith("/ofc/artifacts/sha256/")) {
        byte[] bytes = artifacts.get(path.substring("/ofc/artifacts/sha256/".length()));
        if (bytes == null) {
          send(exchange, 404, new byte[0], Map.of());
        } else {
          send(exchange, 200, bytes, Map.of("Content-Type", "application/octet-stream"));
        }
        return;
      }
      int cursor = cursor(query);
      if (path.equals("/ofc/v1/reports")) {
        page(exchange, "/ofc/v1/reports?x=1", reportItems(), cursor);
        return;
      }
      if (path.equals("/ofc/v1/profiles")) {
        page(exchange, "/ofc/v1/profiles?x=1", profileItems(), cursor);
        return;
      }
      send(exchange, 404, new byte[0], Map.of());
    }
  }

  private List<String> reportItems() {
    List<String> items = new ArrayList<>();
    for (Item item : reports) {
      items.add(
          "{\"id\":\"https://validator.example/reports/x\",\"digest\":{\"algorithm\":\"sha-256\","
              + "\"value\":\""
              + item.digest()
              + "\"},\"href\":\""
              + item.href()
              + "\""
              + (item.issuer() == null ? "" : ",\"issuer\":\"" + item.issuer() + "\"")
              + ",\"kid\":\"k\",\"equivocation\":false,\"validFrom\":\""
              + item.validFrom()
              + "\""
              + (item.withdrawnAt() == null
                  ? ""
                  : ",\"withdrawnAt\":\"" + item.withdrawnAt() + "\"")
              + "}");
    }
    return items;
  }

  private List<String> profileItems() {
    List<String> items = new ArrayList<>();
    for (Profile p : profiles) {
      items.add(
          "{\"id\":\""
              + p.id()
              + "\",\"version\":\""
              + p.version()
              + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
              + p.digest()
              + "\"},\"href\":\"/artifacts/sha256/"
              + p.digest()
              + "\",\"name\":\"n\",\"purpose\":{\"id\":\"p\"},\"definitions\":[]}");
    }
    return items;
  }

  private void page(HttpExchange exchange, String self, List<String> items, int from)
      throws IOException {
    int to = Math.min(items.size(), from + pageSize);
    StringBuilder body = new StringBuilder("{\"items\":[");
    body.append(String.join(",", items.subList(Math.min(from, items.size()), to)));
    body.append(']');
    if (to < items.size()) {
      body.append(",\"next\":\"").append(self).append("&cursor=c%3D").append(to).append('"');
    }
    body.append('}');
    send(
        exchange,
        200,
        body.toString().getBytes(StandardCharsets.UTF_8),
        Map.of("Content-Type", "application/json"));
  }

  private static int cursor(@Nullable String query) {
    if (query == null) {
      return 0;
    }
    for (String parameter : query.split("&", -1)) {
      if (parameter.startsWith("cursor=c%3D")) {
        return Integer.parseInt(parameter.substring("cursor=c%3D".length()));
      }
    }
    return 0;
  }

  private static void send(HttpExchange exchange, int status, byte[] body, Map<String, String> h)
      throws IOException {
    h.forEach((k, v) -> exchange.getResponseHeaders().add(k, v));
    exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(body);
    }
  }
}
