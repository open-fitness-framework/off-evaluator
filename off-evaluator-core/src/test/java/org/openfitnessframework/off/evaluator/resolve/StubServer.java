package org.openfitnessframework.off.evaluator.resolve;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * An in-process stub of the OFC, a mirror or an {@code id} location on 127.0.0.1: answers per
 * request target (path and query), {@code 404} for anything else; records every request target and
 * the most requests in flight at once.
 */
final class StubServer implements AutoCloseable {

  /** A canned answer. */
  @SuppressWarnings("ArrayRecordComponent")
  record Reply(int status, byte[] body, Map<String, String> headers, long delayMillis) {
    static Reply ok(byte[] body) {
      return new Reply(200, body, Map.of("Content-Type", "text/html"), 0);
    }

    static Reply status(int status) {
      return new Reply(status, new byte[0], Map.of(), 0);
    }

    static Reply status(int status, String body) {
      return new Reply(
          status,
          body.getBytes(StandardCharsets.UTF_8),
          Map.of("Content-Type", "application/problem+json"),
          0);
    }

    Reply delayed(long millis) {
      return new Reply(status, body, headers, millis);
    }

    Reply withHeader(String name, String value) {
      Map<String, String> all = new java.util.HashMap<>(headers);
      all.put(name, value);
      return new Reply(status, body, all, delayMillis);
    }
  }

  private final HttpServer server;
  private final Map<String, Reply> answers = new ConcurrentHashMap<>();
  private volatile long defaultDelayMillis;
  final List<String> requests = new CopyOnWriteArrayList<>();

  /** Per request target, the {@code X-Request-Id} it was sent with; "" for none. */
  final Map<String, String> requestIds = new ConcurrentHashMap<>();

  private final AtomicInteger inFlight = new AtomicInteger();
  private final AtomicInteger maxInFlight = new AtomicInteger();

  StubServer() throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 2000);
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext("/", this::handle);
    server.start();
  }

  int port() {
    return server.getAddress().getPort();
  }

  /** {@code http://<host>:<port>/} for a host name the test resolver points at 127.0.0.1. */
  String base(String host) {
    return "http://" + host + ":" + port() + "/";
  }

  StubServer answer(String target, Reply answer) {
    answers.put(target, answer);
    return this;
  }

  StubServer artifact(String prefix, byte[] bytes) {
    return answer(prefix + "artifacts/sha256/" + Fixtures.hex(bytes), Reply.ok(bytes));
  }

  void delayEverything(long millis) {
    defaultDelayMillis = millis;
  }

  int maxInFlight() {
    return maxInFlight.get();
  }

  private void handle(HttpExchange exchange) throws IOException {
    int now = inFlight.incrementAndGet();
    maxInFlight.accumulateAndGet(now, Math::max);
    boolean counted = true;
    try {
      String target = exchange.getRequestURI().getRawPath();
      if (exchange.getRequestURI().getRawQuery() != null) {
        target += "?" + exchange.getRequestURI().getRawQuery();
      }
      requests.add(target);
      String requestId = exchange.getRequestHeaders().getFirst("X-Request-Id");
      requestIds.put(target, requestId == null ? "" : requestId);
      Reply answer = answers.getOrDefault(target, Reply.status(404));
      long delay = Math.max(answer.delayMillis(), defaultDelayMillis);
      if (delay > 0) {
        Thread.sleep(delay);
      }
      answer.headers().forEach((k, v) -> exchange.getResponseHeaders().add(k, v));
      // no longer in flight before the client can see the answer: once it has read the body it may
      // start its next fetch, which must not find this one still counted
      inFlight.decrementAndGet();
      counted = false;
      exchange.sendResponseHeaders(
          answer.status(), answer.body().length == 0 ? -1 : answer.body().length);
      try (OutputStream out = exchange.getResponseBody()) {
        out.write(answer.body());
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (IOException e) {
      // the client went away
    } finally {
      if (counted) {
        inFlight.decrementAndGet();
      }
      exchange.close();
    }
  }

  @Override
  public void close() {
    server.stop(0);
  }
}
