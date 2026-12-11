package org.openfitnessframework.off.evaluator.server;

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
 * An in-process stub of the OFC (a copy of the core's test stub) under the path prefix {@code
 * /ofc/} on 127.0.0.1 (PROJ-11, AC-36): lists profiles by purpose and reports by asset in pages
 * with a cursor, serves artifacts by digest, and can be told to answer a target with something
 * else. Records every request target and its {@code X-Request-Id}.
 */
public final class StubOfc implements AutoCloseable {

  /** A listed report. */
  public record Item(
      String digest, String href, String validFrom, @Nullable String withdrawnAt, String issuer) {
    public Item(String digest, String href, String validFrom, @Nullable String withdrawnAt) {
      this(digest, href, validFrom, withdrawnAt, Appendix.ISSUER);
    }
  }

  /** A listed profile. */
  public record Profile(String id, String version, String digest) {}

  private final HttpServer server;
  private final Map<String, byte[]> artifacts = new ConcurrentHashMap<>();
  private final Map<String, Canned> overrides = new ConcurrentHashMap<>();
  public final List<Item> reports = new CopyOnWriteArrayList<>();
  public final List<Profile> profiles = new CopyOnWriteArrayList<>();
  public final List<String> targets = new CopyOnWriteArrayList<>();
  public final Map<String, String> requestIds = new ConcurrentHashMap<>();
  public volatile int pageSize = 1000;
  public volatile @Nullable Runnable onRequest;

  /** A canned answer for one path (without query) or full target. */
  @SuppressWarnings("ArrayRecordComponent")
  public record Canned(int status, byte[] body, Map<String, String> headers) {
    public static Canned of(int status, String body) {
      return new Canned(
          status,
          body.getBytes(StandardCharsets.UTF_8),
          Map.of("Content-Type", "application/json"));
    }
  }

  public StubOfc() throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 200);
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext("/", this::handle);
    server.start();
  }

  /** {@code http://ofc.test:<port>/ofc/}. */
  public String base() {
    return "http://ofc.test:" + server.getAddress().getPort() + "/ofc/";
  }

  /** Serves the bytes at their digest and returns the lower-case hex. */
  public String put(byte[] bytes) {
    String hex = Digests.sha256(bytes).value();
    artifacts.put(hex, bytes);
    return hex;
  }

  /** Lists a report with its root-relative href, as the OFC does. */
  public String listReport(byte[] bytes, String validFrom, @Nullable String withdrawnAt) {
    String hex = put(bytes);
    reports.add(new Item(hex, "/artifacts/sha256/" + hex, validFrom, withdrawnAt));
    return hex;
  }

  /** Lists a report under the given {@code issuer} (PROJ-12: open trust reads it). */
  public String listReport(
      byte[] bytes, String validFrom, @Nullable String withdrawnAt, String issuer) {
    String hex = put(bytes);
    reports.add(new Item(hex, "/artifacts/sha256/" + hex, validFrom, withdrawnAt, issuer));
    return hex;
  }

  /** The bytes served at a digest. */
  public byte[] artifact(String hex) {
    return java.util.Objects.requireNonNull(artifacts.get(hex), hex);
  }

  public void override(String target, Canned answer) {
    overrides.put(target, answer);
  }

  /** Forgets every listing and override; artifacts stay. */
  public void reset() {
    reports.clear();
    profiles.clear();
    overrides.clear();
    targets.clear();
    requestIds.clear();
    pageSize = 1000;
    onRequest = null;
  }

  public void remove(String hex) {
    artifacts.remove(hex);
  }

  public void stop() {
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
              + "\",\"issuer\":\""
              + item.issuer()
              + "\",\"kid\":\"k\","
              + "\"equivocation\":false,\"validFrom\":\""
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
