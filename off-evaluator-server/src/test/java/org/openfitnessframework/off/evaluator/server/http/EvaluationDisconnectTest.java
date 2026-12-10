package org.openfitnessframework.off.evaluator.server.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.openfitnessframework.off.evaluator.server.TestGateway.claims;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.javalin.Javalin;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.model.Evaluator;
import org.openfitnessframework.off.evaluator.db.DatabaseMigrator;
import org.openfitnessframework.off.evaluator.definition.DefinitionFolder;
import org.openfitnessframework.off.evaluator.evaluate.ByteBudget;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationResult;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationService;
import org.openfitnessframework.off.evaluator.evaluate.StorePolicyAuthority;
import org.openfitnessframework.off.evaluator.fetch.FetchLocation;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;
import org.openfitnessframework.off.evaluator.fetch.Fetcher;
import org.openfitnessframework.off.evaluator.policy.PolicyStore;
import org.openfitnessframework.off.evaluator.resolve.Resolver;
import org.openfitnessframework.off.evaluator.resolve.ResolverSettings;
import org.openfitnessframework.off.evaluator.resolve.StoreTrustPolicies;
import org.openfitnessframework.off.evaluator.server.Appendix;
import org.openfitnessframework.off.evaluator.server.LogCapture;
import org.openfitnessframework.off.evaluator.server.MutableClock;
import org.openfitnessframework.off.evaluator.server.TestDatabase;
import org.openfitnessframework.off.evaluator.server.TestGateway;
import org.openfitnessframework.off.evaluator.server.gateway.GatewayKeys;
import org.openfitnessframework.off.evaluator.server.gateway.GatewaySettings;
import org.openfitnessframework.off.evaluator.server.gateway.TokenVerifier;
import org.openfitnessframework.off.evaluator.server.logging.JsonLineEncoder;
import org.slf4j.LoggerFactory;

/** EC-6: a caller who closes the connection during an evaluation cancels its fetches and bytes. */
class EvaluationDisconnectTest {

  private static final Instant NOW = Instant.parse("2026-11-28T12:00:05Z");
  private static final String OFC_HOST = "ofc.test";

  @TempDir static Path folder;

  private static EmbeddedPostgres postgres;
  private static TestGateway gateway;
  private static SlowOfc ofc;
  private static Javalin app;
  private static Appendix appendix;
  private static ByteBudget budget;

  @BeforeAll
  static void start() throws Exception {
    postgres = EmbeddedPostgres.start();
    new DatabaseMigrator().migrate(TestDatabase.settings(postgres));
    gateway = new TestGateway();
    appendix = new Appendix();
    ofc = new SlowOfc();
    Files.write(folder.resolve("completeness.json"), appendix.completeness);
    MutableClock clock = new MutableClock(NOW);
    PolicyStore store = new PolicyStore(postgres.getPostgresDatabase(), clock, UUID::randomUUID);
    FetchRules rules = FetchRules.of(List.of(OFC_HOST), List.of());
    Resolver resolver =
        new Resolver(
            new ResolverSettings(
                FetchLocation.base("http://" + OFC_HOST + ":" + ofc.port() + "/", rules),
                List.of(),
                List.of(),
                Duration.ofMinutes(1),
                ResolverSettings.DEFAULT_PARALLELISM,
                Duration.ofMinutes(2),
                ResolverSettings.DEFAULT_CACHE_BYTES),
            rules,
            host -> List.of(InetAddress.getLoopbackAddress()),
            new StoreTrustPolicies(store),
            clock);
    EvaluationService service =
        new EvaluationService(
            resolver,
            new StorePolicyAuthority(store),
            DefinitionFolder.read(folder),
            new Evaluator("https://ova.test/ova", "9.9.9"),
            Clock.fixed(NOW, ZoneOffset.UTC),
            UUID::randomUUID);
    budget = new ByteBudget(64L << 20, Duration.ofSeconds(30));
    GatewaySettings settings = SignedInApiTest.settings(gateway);
    GatewayKeys keys =
        new GatewayKeys(
            settings.jwksUrl(),
            settings.jwksMaxAge(),
            new Fetcher(FetchRules.of(List.of("127.0.0.1"), List.of())),
            clock);
    app =
        OvaServer.create(
                0,
                () -> true,
                OpenApiDocument.loadAsJson(),
                new SignedInApi(
                    new TokenVerifier(settings, keys, clock),
                    store,
                    ProblemCatalogue.load(),
                    new EvaluationApi(service, budget, 1L << 20)))
            .start();
  }

  @AfterAll
  static void stop() throws IOException {
    app.stop();
    ofc.close();
    gateway.close();
    postgres.close();
  }

  @Test
  void ec6ClosingTheConnectionCancelsTheFetchesAndReleasesTheBytes() throws Exception {
    ListAppender<ILoggingEvent> appender = LogCapture.listAppender();
    appender.start();
    Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    root.addAppender(appender);
    try {
      String token =
          gateway.es256(claims(NOW, "alice", "org-" + UUID.randomUUID(), List.of("ova:evaluate")));
      byte[] body =
          appendix.request(
              appendix.policyRef(),
              List.of(
                  Appendix.ref(
                      "https://reports.example/r1",
                      appendix.report("https://reports.example/r1"))));
      try (Socket caller = new Socket(InetAddress.getLoopbackAddress(), app.port())) {
        OutputStream out = caller.getOutputStream();
        out.write(
            ("POST /v1/evaluations HTTP/1.1\r\nHost: ova.test\r\nAuthorization: Bearer "
                    + token
                    + "\r\nContent-Type: application/json\r\nContent-Length: "
                    + body.length
                    + "\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
        assertThat(ofc.serving.await(10, TimeUnit.SECONDS)).isTrue();
        waitFor(() -> budget.used() > 0, "the fetch holds bytes");
      }
      // the caller has gone: the fetches stop and the bytes go back long before the slow OFC ends
      waitFor(() -> ofc.aborted.get() > 0, "the OFC sees its download aborted");
      waitFor(() -> budget.used() == 0, "the budget is free again");
      waitFor(
          () ->
              appender.list.stream()
                  .anyMatch(e ->
                      JsonLineEncoder.line(e)
                          .matches(
                              ".*\"event\":\"evaluation.cancelled\",\"requestId\":\"[^\"]+\","
                                  + "\"reason\":\"caller-closed\",\"durationMs\":\\d+}")),
          "one log line for the cancelled evaluation");
      assertThat(ofc.finished.get()).isFalse();
      assertThat(appender.list)
          .filteredOn(e -> e.getLevel().isGreaterOrEqual(Level.WARN))
          .isEmpty();
    } finally {
      root.detachAppender(appender);
    }
  }

  @Test
  void aWatchedEvaluationKeepsTheConnectionUsable() throws Exception {
    ofc.notFound = true;
    try (Socket caller = new Socket(InetAddress.getLoopbackAddress(), app.port())) {
      caller.setSoTimeout(30_000);
      String token =
          gateway.es256(claims(NOW, "alice", "org-" + UUID.randomUUID(), List.of("ova:evaluate")));
      byte[] body = appendix.request(appendix.policyRef(), List.of());
      for (int i = 0; i < 2; i++) {
        post(caller.getOutputStream(), token, body);
        String head = readAnswer(caller.getInputStream());
        assertThat(head).startsWith("HTTP/1.1 200").doesNotContainIgnoringCase("connection: close");
      }
    } finally {
      ofc.notFound = false;
    }
  }

  private static void post(OutputStream out, String token, byte[] body) throws IOException {
    out.write(
        ("POST /v1/evaluations HTTP/1.1\r\nHost: ova.test\r\nAuthorization: Bearer "
                + token
                + "\r\nContent-Type: application/json\r\nContent-Length: "
                + body.length
                + "\r\n\r\n")
            .getBytes(StandardCharsets.US_ASCII));
    out.write(body);
    out.flush();
  }

  /** Reads one answer with {@code Content-Length}; returns its head. */
  private static String readAnswer(InputStream in) throws IOException {
    StringBuilder head = new StringBuilder();
    while (!head.toString().endsWith("\r\n\r\n")) {
      int b = in.read();
      if (b < 0) {
        throw new IOException("connection closed");
      }
      head.append((char) b);
    }
    long length = 0;
    for (String line : head.toString().lines().toList()) {
      if (line.toLowerCase(java.util.Locale.ROOT).startsWith("content-length:")) {
        length = Long.parseLong(line.substring("content-length:".length()).trim());
      }
    }
    assertThat(in.readNBytes((int) length)).hasSize((int) length);
    return head.toString();
  }

  @Test
  void anOpenConnectionGetsTheResultAndFailuresPassThrough() throws Exception {
    EvaluationResult future = new EvaluationResult.EvaluatedAtInFuture();
    assertThat(EvaluationApi.watched(() -> future, CallerConnection.UNWATCHED)).contains(future);
    assertThatThrownBy(() ->
            EvaluationApi.watched(
                () -> {
                  throw new IllegalStateException("store down");
                },
                CallerConnection.UNWATCHED))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("store down");
  }

  @Test
  void aClosedConnectionInterruptsTheEvaluationAndWaitsForIt() throws Exception {
    AtomicBoolean interrupted = new AtomicBoolean();
    CallerConnection gone =
        new CallerConnection() {
          @Override
          public boolean closed() {
            return true;
          }

          @Override
          public boolean sentMore() {
            return false;
          }
        };
    Optional<EvaluationResult> result =
        EvaluationApi.watched(
            () -> {
              try {
                Thread.sleep(Duration.ofMinutes(1));
              } catch (InterruptedException e) {
                interrupted.set(true);
              }
              return new EvaluationResult.EvaluatedAtInFuture();
            },
            gone);
    assertThat(result).isEmpty();
    assertThat(interrupted).isTrue();
  }

  private static void waitFor(java.util.function.BooleanSupplier condition, String what)
      throws InterruptedException {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!condition.getAsBoolean()) {
      if (System.nanoTime() > end) {
        throw new AssertionError("timed out waiting until " + what);
      }
      Thread.sleep(20);
    }
  }

  /** An OFC that sends every artifact slowly: 1 KiB every 50 ms of a 4 MiB answer. */
  private static final class SlowOfc implements AutoCloseable {
    private static final int SIZE = 4 << 20;
    private static final int CHUNK = 1024;

    final CountDownLatch serving = new CountDownLatch(1);
    final AtomicInteger aborted = new AtomicInteger();
    final AtomicBoolean finished = new AtomicBoolean();
    volatile boolean notFound;
    private final ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());

    SlowOfc() throws IOException {
      Thread.ofVirtual().start(this::accept);
    }

    int port() {
      return server.getLocalPort();
    }

    private void accept() {
      while (!server.isClosed()) {
        try {
          Socket socket = server.accept();
          Thread.ofVirtual().start(() -> serve(socket));
        } catch (IOException e) {
          return;
        }
      }
    }

    private void serve(Socket socket) {
      try (socket) {
        InputStream in = socket.getInputStream();
        int matched = 0;
        while (matched < 4) {
          int b = in.read();
          if (b < 0) {
            return;
          }
          matched = (b == "\r\n\r\n".charAt(matched)) ? matched + 1 : (b == '\r' ? 1 : 0);
        }
        OutputStream out = socket.getOutputStream();
        if (notFound) {
          Thread.sleep(400);
          out.write(
              "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n"
                  .getBytes(StandardCharsets.US_ASCII));
          out.flush();
          return;
        }
        out.write(
            ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                    + SIZE
                    + "\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII));
        out.flush();
        serving.countDown();
        byte[] chunk = new byte[CHUNK];
        for (int sent = 0; sent < SIZE; sent += CHUNK) {
          out.write(chunk);
          out.flush();
          Thread.sleep(50);
        }
        finished.set(true);
      } catch (IOException e) {
        aborted.incrementAndGet();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }

    @Override
    public void close() throws IOException {
      server.close();
    }
  }
}
