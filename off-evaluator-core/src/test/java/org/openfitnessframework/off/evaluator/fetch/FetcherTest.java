package org.openfitnessframework.off.evaluator.fetch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FetcherTest {

  private static final FetchRules LOCAL =
      FetchRules.of(List.of("127.0.0.1", "gateway.test"), List.of());

  private static Fetcher fetcher(FetchRules rules) {
    return new Fetcher(
        rules,
        host ->
            host.equals("gateway.test")
                ? List.of(InetAddress.getLoopbackAddress())
                : HostResolver.SYSTEM.resolve(host),
        1024,
        Duration.ofSeconds(3));
  }

  private static FetchResult get(FetchRules rules, String url) {
    return fetcher(rules).get(URI.create(url), "application/json");
  }

  private static String ok(String body) {
    return "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
        + body.length()
        + "\r\n\r\n"
        + body;
  }

  @Test
  void fetchesFromAnAllowlistedHttpHost() throws IOException {
    try (RawServer server = RawServer.answering(ok("{\"keys\":[]}"))) {
      FetchResult result = get(LOCAL, "http://127.0.0.1:" + server.port() + "/jwks.json?x=1");

      assertThat(result).isInstanceOf(FetchResult.Fetched.class);
      FetchResult.Fetched fetched = (FetchResult.Fetched) result;
      assertThat(fetched.status()).isEqualTo(200);
      assertThat(fetched.contentType()).isEqualTo("application/json");
      assertThat(new String(fetched.body(), StandardCharsets.UTF_8)).isEqualTo("{\"keys\":[]}");
      assertThat(server.requests.getFirst())
          .startsWith("GET /jwks.json?x=1 HTTP/1.1\r\n")
          .contains("Host: 127.0.0.1:" + server.port() + "\r\n")
          .contains("Accept: application/json\r\n");
      assertThat(fetched.toString()).doesNotContain("keys");
      assertThat(fetched)
          .isEqualTo(new FetchResult.Fetched(200, "application/json", fetched.body()));
      assertThat(fetched.hashCode())
          .isEqualTo(new FetchResult.Fetched(200, "application/json", fetched.body()).hashCode());
    }
  }

  @Test
  void connectsToTheCheckedAddressAndSendsTheHostName() throws IOException {
    try (RawServer server = RawServer.answering(ok("{}"))) {
      FetchResult result = get(LOCAL, "http://gateway.test:" + server.port());

      assertThat(result).isInstanceOf(FetchResult.Fetched.class);
      assertThat(server.requests.getFirst())
          .startsWith("GET / HTTP/1.1\r\n")
          .contains("Host: gateway.test:" + server.port() + "\r\n");
    }
  }

  @Test
  void readsChunkedBodiesAndBodiesUntilTheEnd() throws IOException {
    String chunked =
        "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n4;ext=1\r\n{\"a\"\r\n3\r\n:1}\r\n0\r\nX-T: 1\r\n\r\n";
    try (RawServer server = RawServer.answering(chunked)) {
      FetchResult.Fetched fetched =
          (FetchResult.Fetched) get(LOCAL, "http://127.0.0.1:" + server.port() + "/");
      assertThat(new String(fetched.body(), StandardCharsets.UTF_8)).isEqualTo("{\"a\":1}");
      assertThat(fetched.contentType()).isNull();
    }
    try (RawServer server = RawServer.answering("HTTP/1.0 200 OK\r\n\r\n{\"b\":2}")) {
      FetchResult.Fetched fetched =
          (FetchResult.Fetched) get(LOCAL, "http://127.0.0.1:" + server.port() + "/");
      assertThat(new String(fetched.body(), StandardCharsets.UTF_8)).isEqualTo("{\"b\":2}");
    }
  }

  @Test
  void refusesRedirectsWithoutFollowingThem() throws IOException {
    try (RawServer target = RawServer.answering(ok("{}"));
        RawServer server =
            RawServer.answering(
                "HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:"
                    + target.port()
                    + "/\r\nContent-Length: 0\r\n\r\n")) {
      FetchResult result = get(LOCAL, "http://127.0.0.1:" + server.port() + "/");

      assertThat(result).isEqualTo(new FetchResult.Failed(FetchFailure.REDIRECT, 302));
      assertThat(target.requests).isEmpty();
    }
  }

  @Test
  void refusesOtherStatuses() throws IOException {
    try (RawServer server =
        RawServer.answering("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n")) {
      assertThat(get(LOCAL, "http://127.0.0.1:" + server.port() + "/"))
          .isEqualTo(new FetchResult.Failed(FetchFailure.HTTP_STATUS, 404));
    }
    try (RawServer server = RawServer.answering("HTTP/1.1 101 Switching\r\n\r\n")) {
      assertThat(get(LOCAL, "http://127.0.0.1:" + server.port() + "/"))
          .isEqualTo(new FetchResult.Failed(FetchFailure.HTTP_STATUS, 101));
    }
  }

  @Test
  void refusesBodiesOverTheLimit() throws IOException {
    String big = "x".repeat(1025);
    try (RawServer server = RawServer.answering(ok(big))) {
      assertThat(get(LOCAL, "http://127.0.0.1:" + server.port() + "/"))
          .isEqualTo(new FetchResult.Failed(FetchFailure.TOO_LARGE));
    }
    try (RawServer server = RawServer.answering("HTTP/1.1 200 OK\r\n\r\n" + big)) {
      assertThat(get(LOCAL, "http://127.0.0.1:" + server.port() + "/"))
          .isEqualTo(new FetchResult.Failed(FetchFailure.TOO_LARGE));
    }
    String chunks =
        "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n200\r\n"
            + "y".repeat(512)
            + "\r\n201\r\n"
            + "y".repeat(513)
            + "\r\n0\r\n\r\n";
    try (RawServer server = RawServer.answering(chunks)) {
      assertThat(get(LOCAL, "http://127.0.0.1:" + server.port() + "/"))
          .isEqualTo(new FetchResult.Failed(FetchFailure.TOO_LARGE));
    }
    try (RawServer server =
        RawServer.answering("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\nfffffffff\r\n")) {
      assertThat(get(LOCAL, "http://127.0.0.1:" + server.port() + "/"))
          .isEqualTo(new FetchResult.Failed(FetchFailure.TOO_LARGE));
    }
  }

  @Test
  void refusesSlowAnswers() throws IOException {
    try (RawServer server = RawServer.slow(ok("{}"), 1_500)) {
      Fetcher fetcher = new Fetcher(LOCAL, HostResolver.SYSTEM, 1024, Duration.ofMillis(300));
      long start = System.nanoTime();
      FetchResult result =
          fetcher.get(URI.create("http://127.0.0.1:" + server.port() + "/"), "*/*");

      assertThat(result).isEqualTo(new FetchResult.Failed(FetchFailure.TIMEOUT));
      assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(1_400));
    }
  }

  @Test
  void refusesSlowResolution() {
    Fetcher fetcher =
        new Fetcher(
            LOCAL,
            host -> {
              try {
                Thread.sleep(2_000);
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
              return List.of(InetAddress.getLoopbackAddress());
            },
            1024,
            Duration.ofMillis(200));
    assertThat(fetcher.get(URI.create("http://gateway.test/"), "*/*"))
        .isEqualTo(new FetchResult.Failed(FetchFailure.TIMEOUT));
  }

  @Test
  void refusesMalformedAnswers() throws IOException {
    for (String answer :
        List.of(
            "SMTP ready\r\n\r\n",
            "HTTP/1.1 2x0 OK\r\n\r\n",
            "HTTP/1.1 200 OK\r\nno colon here\r\n\r\n",
            "HTTP/1.1 200 OK\r\nContent-Length: abc\r\n\r\n",
            "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nContent-Length: 3\r\n\r\nab",
            "HTTP/1.1 200 OK\r\nContent-Length: 10\r\n\r\nab",
            "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\nzz\r\n",
            "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n2\r\nabX\r\n0\r\n\r\n",
            "HTTP/1.1 200 OK\r\nX: " + "h".repeat(Fetcher.MAX_HEAD_BYTES) + "\r\n\r\n",
            "HTTP/1.1 200")) {
      try (RawServer server = RawServer.answering(answer)) {
        assertThat(get(LOCAL, "http://127.0.0.1:" + server.port() + "/"))
            .as(answer.length() > 60 ? answer.substring(0, 60) : answer)
            .isEqualTo(new FetchResult.Failed(FetchFailure.MALFORMED_RESPONSE));
      }
    }
  }

  @Test
  void refusesUrlsThatBreakTheRules() {
    for (String url :
        List.of(
            "/relative",
            "mailto:a@b.example",
            "ftp://127.0.0.1/",
            "http://public.example/jwks.json",
            "https://user:pw@public.example/",
            "https:///nohost")) {
      assertThat(get(LOCAL, url))
          .as(url)
          .isEqualTo(new FetchResult.Failed(FetchFailure.URL_REFUSED));
    }
  }

  @Test
  void refusesNonPublicAddressesOfHostsNotOnTheAllowlist() {
    Fetcher fetcher =
        new Fetcher(
            FetchRules.defaults(),
            host ->
                List.of(InetAddress.getByName("203.0.113.7"), InetAddress.getByName("10.1.2.3")),
            1024,
            Duration.ofSeconds(1));
    assertThat(fetcher.get(URI.create("https://mixed.example/"), "*/*"))
        .isEqualTo(new FetchResult.Failed(FetchFailure.ADDRESS_REFUSED));
    assertThat(get(FetchRules.defaults(), "https://127.0.0.1/"))
        .isEqualTo(new FetchResult.Failed(FetchFailure.ADDRESS_REFUSED));
  }

  @Test
  void classifiesAddresses() throws UnknownHostException {
    for (String address :
        List.of(
            "127.0.0.1",
            "10.0.0.1",
            "172.16.5.4",
            "192.168.1.1",
            "169.254.169.254",
            "0.0.0.0",
            "0.1.2.3",
            "224.0.0.1",
            "::1",
            "::",
            "fe80::1",
            "fc00::1",
            "fd12:3456::1",
            "ff02::1",
            "::ffff:127.0.0.1")) {
      assertThat(Fetcher.isPublic(InetAddress.getByName(address))).as(address).isFalse();
    }
    for (String address : List.of("203.0.113.7", "8.8.8.8", "2001:db8::1", "2606:4700::1111")) {
      assertThat(Fetcher.isPublic(InetAddress.getByName(address))).as(address).isTrue();
    }
  }

  @Test
  void reportsUnresolvableHostsAndRefusedConnections() throws IOException {
    Fetcher unresolvable =
        new Fetcher(
            LOCAL,
            host -> {
              throw new UnknownHostException(host);
            },
            1024,
            Duration.ofSeconds(1));
    assertThat(unresolvable.get(URI.create("http://gateway.test/"), "*/*"))
        .isEqualTo(new FetchResult.Failed(FetchFailure.UNRESOLVABLE));
    Fetcher empty = new Fetcher(LOCAL, host -> List.of(), 1024, Duration.ofSeconds(1));
    assertThat(empty.get(URI.create("http://gateway.test/"), "*/*"))
        .isEqualTo(new FetchResult.Failed(FetchFailure.UNRESOLVABLE));

    int closedPort;
    try (ServerSocket socket = new ServerSocket(0)) {
      closedPort = socket.getLocalPort();
    }
    assertThat(get(LOCAL, "http://127.0.0.1:" + closedPort + "/"))
        .isEqualTo(new FetchResult.Failed(FetchFailure.CONNECT_FAILED));
  }

  @Test
  void readsHostListsAndNormalisesHosts() {
    assertThat(FetchRules.parseHostList(" Gateway.Test, ,[::1],10.0.0.5,"))
        .containsExactly("gateway.test", "::1", "10.0.0.5");
    assertThat(FetchRules.parseHostList(null)).isEmpty();
    FetchRules rules = FetchRules.of(List.of("Gateway.Test", " ", "[::1]"), List.of());
    assertThat(rules.allowedHosts()).containsExactlyInAnyOrder("gateway.test", "::1");
    assertThat(rules.isAllowlisted("GATEWAY.test")).isTrue();
    assertThat(rules.isAllowlisted("[::1]")).isTrue();
    assertThat(rules.isAllowlisted("other.test")).isFalse();
    assertThat(rules.urlProblem(URI.create("http://[::1]:8080/x"))).isEmpty();
    assertThat(rules.urlProblem(URI.create("HTTPS://public.example/x"))).isEmpty();
    assertThat(rules.extraCertificates()).isEmpty();
  }

  @Test
  void refusesUnreadableCaFiles(@TempDir Path dir) throws IOException {
    assertThatThrownBy(() -> FetchRules.readCertificates(dir.resolve("missing.pem")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("the file cannot be read");
    Path empty = Files.writeString(dir.resolve("empty.pem"), "");
    assertThatThrownBy(() -> FetchRules.readCertificates(empty))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("the file holds no certificate");
    Path garbage =
        Files.writeString(
            dir.resolve("garbage.pem"),
            "-----BEGIN CERTIFICATE-----\nnot base64 !!\n-----END CERTIFICATE-----\n");
    assertThatThrownBy(() -> FetchRules.readCertificates(garbage))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("the file holds no valid PEM certificate");
  }
}
