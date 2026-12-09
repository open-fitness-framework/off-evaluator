package org.openfitnessframework.off.evaluator.fetch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** PROJ-7, AC-39: a fetch takes the bytes it receives and gives back what it does not keep. */
class FetcherAllowanceTest {

  private static final FetchRules LOCAL = FetchRules.of(List.of("127.0.0.1"), List.of());
  private static final Fetcher FETCHER =
      new Fetcher(
          LOCAL,
          HostResolver.SYSTEM,
          new FetchLimits(1024 * 1024, Duration.ofSeconds(3), Duration.ofSeconds(3), 64));

  /** Counts what is held; can refuse beyond a limit. */
  static final class Counting implements Allowance {
    final AtomicLong held = new AtomicLong();
    final AtomicLong most = new AtomicLong();
    private final long refuseAbove;

    Counting(long refuseAbove) {
      this.refuseAbove = refuseAbove;
    }

    @Override
    public void take(long bytes) {
      long now = held.addAndGet(bytes);
      most.accumulateAndGet(now, Math::max);
      if (now > refuseAbove) {
        held.addAndGet(-bytes);
        throw new IllegalStateException("no room");
      }
    }

    @Override
    public void give(long bytes) {
      held.addAndGet(-bytes);
    }
  }

  private static FetchResult get(RawServer server, Allowance allowance) {
    return FETCHER.get(
        FetchLocation.base("http://127.0.0.1:" + server.port() + "/", LOCAL), "*/*", allowance);
  }

  private static String body(int size) {
    return "x".repeat(size);
  }

  @Test
  void aBodyWithLengthStaysTakenExactly() throws IOException {
    String body = body(100_000);
    try (RawServer server =
        RawServer.answering(
            "HTTP/1.1 200 OK\r\nContent-Length: " + body.length() + "\r\n\r\n" + body)) {
      Counting allowance = new Counting(Long.MAX_VALUE);
      assertThat(get(server, allowance)).isInstanceOf(FetchResult.Fetched.class);
      assertThat(allowance.held).hasValue(body.length());
    }
  }

  @Test
  void aBodyUntilTheEndIsTakenAsItArrives() throws IOException {
    String body = body(200_000);
    try (RawServer server = RawServer.answering("HTTP/1.0 200 OK\r\n\r\n" + body)) {
      Counting allowance = new Counting(Long.MAX_VALUE);
      assertThat(get(server, allowance)).isInstanceOf(FetchResult.Fetched.class);
      assertThat(allowance.held).hasValue(body.length());
      assertThat(allowance.most.get()).isLessThan(body.length() + 2 * 64 * 1024 + 8192);
    }
  }

  @Test
  void aChunkedBodyIsTakenAsItArrives() throws IOException {
    String chunk = body(70_000);
    String hex = Integer.toHexString(chunk.length());
    try (RawServer server =
        RawServer.answering(
            "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n"
                + hex
                + "\r\n"
                + chunk
                + "\r\n"
                + hex
                + "\r\n"
                + chunk
                + "\r\n0\r\n\r\n")) {
      Counting allowance = new Counting(Long.MAX_VALUE);
      assertThat(get(server, allowance)).isInstanceOf(FetchResult.Fetched.class);
      assertThat(allowance.held).hasValue(2L * chunk.length());
    }
  }

  @Test
  void aFailureGivesEverythingBack() throws IOException {
    try (RawServer server =
        RawServer.answering("HTTP/1.1 200 OK\r\nContent-Length: 1000\r\n\r\nshort")) {
      Counting allowance = new Counting(Long.MAX_VALUE);
      assertThat(get(server, allowance)).isInstanceOf(FetchResult.Failed.class);
      assertThat(allowance.held).hasValue(0);
    }
    try (RawServer server =
        RawServer.answering("HTTP/1.1 404 Not Found\r\nContent-Length: 2\r\n\r\nno")) {
      Counting allowance = new Counting(Long.MAX_VALUE);
      assertThat(get(server, allowance)).isInstanceOf(FetchResult.Failed.class);
      assertThat(allowance.held).hasValue(0);
    }
  }

  @Test
  void aRefusalOfTheAllowanceEndsTheFetchAndGivesBack() throws IOException {
    String body = body(300_000);
    try (RawServer server = RawServer.answering("HTTP/1.0 200 OK\r\n\r\n" + body)) {
      Counting allowance = new Counting(100_000);
      assertThatThrownBy(() -> get(server, allowance)).hasMessage("no room");
      assertThat(allowance.held).hasValue(0);
    }
  }

  @Test
  void anInterruptedWaitEndsTheFetch() throws Exception {
    String body = body(300_000);
    try (RawServer server = RawServer.answering("HTTP/1.0 200 OK\r\n\r\n" + body)) {
      Allowance interrupted =
          new Allowance() {
            @Override
            public void take(long bytes) throws InterruptedException {
              throw new InterruptedException("stop");
            }

            @Override
            public void give(long bytes) {
              throw new AssertionError("nothing was taken");
            }
          };
      FetchResult result = get(server, interrupted);
      assertThat(Thread.interrupted()).isTrue();
      assertThat(result).isInstanceOf(FetchResult.Failed.class);
    }
  }
}
