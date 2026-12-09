package org.openfitnessframework.off.evaluator.fetch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** PROJ-6: the fetcher's own limits and the short error body. */
class FetchLimitsTest {

  private static final FetchRules LOCAL = FetchRules.of(List.of("127.0.0.1"), List.of());

  private static Fetcher fetcher(int errorBodyBytes) {
    return new Fetcher(
        LOCAL,
        host -> List.of(InetAddress.getLoopbackAddress()),
        new FetchLimits(1024, Duration.ofSeconds(1), Duration.ofSeconds(3), errorBodyBytes));
  }

  private static FetchResult get(Fetcher fetcher, RawServer server) {
    return fetcher.get(URI.create("http://127.0.0.1:" + server.port() + "/a"), "*/*");
  }

  @Test
  void readsAShortErrorBodyWhenAsked() throws IOException {
    String gone = "HTTP/1.1 410 Gone\r\nContent-Length: 7\r\n\r\n{\"a\":1}";
    try (RawServer server = RawServer.answering(gone)) {
      FetchResult.Failed failed = (FetchResult.Failed) get(fetcher(64), server);
      assertThat(failed.failure()).isEqualTo(FetchFailure.HTTP_STATUS);
      assertThat(failed.status()).isEqualTo(410);
      assertThat(new String(failed.errorBody(), StandardCharsets.UTF_8)).isEqualTo("{\"a\":1}");
      assertThat(failed)
          .isEqualTo(
              new FetchResult.Failed(
                  FetchFailure.HTTP_STATUS, 410, "{\"a\":1}".getBytes(StandardCharsets.UTF_8)));
      assertThat(failed.hashCode())
          .isEqualTo(
              new FetchResult.Failed(
                      FetchFailure.HTTP_STATUS, 410, "{\"a\":1}".getBytes(StandardCharsets.UTF_8))
                  .hashCode());
      assertThat(failed).isNotEqualTo(new FetchResult.Failed(FetchFailure.HTTP_STATUS, 410));
      assertThat(failed.toString()).doesNotContain("{").contains("7 bytes");
    }
    // without asking, no body
    try (RawServer server = RawServer.answering(gone)) {
      assertThat(get(fetcher(0), server))
          .isEqualTo(new FetchResult.Failed(FetchFailure.HTTP_STATUS, 410));
    }
  }

  @Test
  void readsChunkedAndUnsizedErrorBodies() throws IOException {
    try (RawServer server =
        RawServer.answering(
            "HTTP/1.1 410 Gone\r\nTransfer-Encoding: chunked\r\n\r\n2\r\n{}\r\n0\r\n\r\n")) {
      assertThat(((FetchResult.Failed) get(fetcher(64), server)).errorBody()).hasSize(2);
    }
    try (RawServer server = RawServer.answering("HTTP/1.1 410 Gone\r\n\r\n{}")) {
      assertThat(((FetchResult.Failed) get(fetcher(64), server)).errorBody()).hasSize(2);
    }
  }

  @Test
  void anErrorBodyOverItsLimitOrBrokenIsLeftOut() throws IOException {
    try (RawServer server =
        RawServer.answering("HTTP/1.1 410 Gone\r\nContent-Length: 100\r\n\r\n" + "x".repeat(100))) {
      assertThat(get(fetcher(10), server))
          .isEqualTo(new FetchResult.Failed(FetchFailure.HTTP_STATUS, 410));
    }
    try (RawServer server = RawServer.answering("HTTP/1.1 410 Gone\r\n\r\n" + "x".repeat(100))) {
      assertThat(get(fetcher(10), server))
          .isEqualTo(new FetchResult.Failed(FetchFailure.HTTP_STATUS, 410));
    }
  }

  @Test
  void checksItsValues() {
    Duration second = Duration.ofSeconds(1);
    assertThatThrownBy(() -> new FetchLimits(-1, second, second, 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new FetchLimits(1, second, second, -1))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new FetchLimits(1, Duration.ZERO, second, 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new FetchLimits(1, second, Duration.ofSeconds(-1), 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new FetchLimits(1, Duration.ofSeconds(-1), second, 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new FetchLimits(1, second, Duration.ZERO, 0))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
