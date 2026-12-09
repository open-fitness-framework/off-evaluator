package org.openfitnessframework.off.evaluator.server.health;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.evaluator.fetch.FetchLocation;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;
import org.openfitnessframework.off.evaluator.fetch.HostResolver;

/** PROJ-3 AC-8, AC-9: the component {@code ofc}. */
class OfcComponentTest {

  private static final FetchRules RULES = FetchRules.of(List.of("127.0.0.1"), List.of());

  private HttpServer server;
  private final AtomicInteger status = new AtomicInteger(200);
  private final List<String> paths = new CopyOnWriteArrayList<>();
  private volatile Duration delay = Duration.ZERO;

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext(
        "/",
        exchange -> {
          paths.add(exchange.getRequestURI().getRawPath());
          try {
            Thread.sleep(delay);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          byte[] body = "{\"status\":\"up\"}".getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(status.get(), body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
    server.start();
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  private OfcComponent component(String base) {
    return new OfcComponent(
        FetchLocation.base(base, RULES), RULES, HostResolver.SYSTEM, Duration.ofSeconds(30));
  }

  private String base() {
    return "http://127.0.0.1:" + server.getAddress().getPort() + "/ofc/";
  }

  @Test
  void isNotCriticalAndNamedOfc() {
    OfcComponent ofc = component(base());
    assertThat(ofc.name()).isEqualTo("ofc");
    assertThat(ofc.critical()).isFalse();
  }

  @Test
  void upWhenReadyzUnderTheBaseAnswers200() {
    assertThat(component(base()).check()).isEqualTo(Outcome.UP);
    assertThat(paths).containsExactly("/ofc/readyz");
  }

  @Test
  void downWithTheStatusOtherwise() {
    status.set(503);
    assertThat(component(base()).check()).isEqualTo(Outcome.down("status 503"));
    status.set(204);
    assertThat(component(base()).check()).isEqualTo(Outcome.down("status 204"));
    status.set(302);
    assertThat(component(base()).check()).isEqualTo(Outcome.down("status 302"));
  }

  @Test
  void downWhenNothingListens() throws IOException {
    int closed;
    try (ServerSocket socket = new ServerSocket(0)) {
      closed = socket.getLocalPort();
    }
    assertThat(component("http://127.0.0.1:" + closed + "/").check())
        .isEqualTo(Outcome.down("connect failed"));
  }

  @Test
  void downWhenTheHostIsNotAllowed() {
    FetchRules strict = FetchRules.of(List.of(), List.of());
    OfcComponent ofc =
        new OfcComponent(
            FetchLocation.base("https://localhost/", strict),
            strict,
            HostResolver.SYSTEM,
            Duration.ofSeconds(30));
    assertThat(ofc.check()).isEqualTo(Outcome.down("address refused"));
  }

  @Test
  void timeoutAfterAtMostTheCheckLimit() {
    delay = Duration.ofSeconds(10);
    long start = System.nanoTime();
    Outcome outcome = component(base()).check();
    Duration took = Duration.ofNanos(System.nanoTime() - start);

    assertThat(outcome).isEqualTo(Outcome.down(Outcome.TIMEOUT));
    assertThat(took).isLessThan(Duration.ofMillis(3_500));
  }

  @Test
  void aShorterFetchTimeoutIsKept() {
    delay = Duration.ofSeconds(5);
    OfcComponent ofc =
        new OfcComponent(
            FetchLocation.base(base(), RULES), RULES, HostResolver.SYSTEM, Duration.ofMillis(300));
    long start = System.nanoTime();
    assertThat(ofc.check()).isEqualTo(Outcome.down(Outcome.TIMEOUT));
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
  }
}
