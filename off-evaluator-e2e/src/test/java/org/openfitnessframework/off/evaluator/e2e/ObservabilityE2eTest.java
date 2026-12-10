package org.openfitnessframework.off.evaluator.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * PROJ-13 in the test environment: the OVA logs JSON lines and serves metrics on its management
 * port (AC-21); a second OVA that gets only the probes stays within the idle memory budget (AC-22).
 *
 * <p>Addresses: {@code E2E_METRICS_URL} (default {@code http://localhost:9464/metrics}), {@code
 * E2E_IDLE_URL} (default {@code http://localhost:8081}) and {@code E2E_IDLE_METRICS_URL} (default
 * {@code http://localhost:9465/metrics}). {@code E2E_NO_DOCKER=1} skips what needs the Docker CLI
 * and the idle instance.
 */
class ObservabilityE2eTest {

  /** AC-22: 256 MiB. */
  private static final double IDLE_RSS_LIMIT = 268_435_456;

  private static final Pattern BUILD_INFO =
      Pattern.compile("(?m)^ova_build_info\\{([^}]*)} 1(\\.0)?$");
  private static final Pattern RSS =
      Pattern.compile("(?m)^process_resident_memory_bytes ([0-9.Ee+]+)$");
  private static final HttpClient CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  private static String setting(String name, String fallback) {
    String value = System.getenv(name);
    return value == null || value.isBlank() ? fallback : value;
  }

  private static HttpResponse<String> get(String url) throws Exception {
    return CLIENT.send(
        HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10)).GET().build(),
        HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void ac21MetricsNameTheImageVersion() throws Exception {
    HttpResponse<String> metrics = get(setting("E2E_METRICS_URL", "http://localhost:9464/metrics"));
    assertThat(metrics.statusCode()).isEqualTo(200);
    Matcher info = BUILD_INFO.matcher(metrics.body());
    assertThat(info.find()).as("ova_build_info in /metrics").isTrue();
    if (E2eCompose.docker()) {
      String version = E2eCompose.imageLabel("org.opencontainers.image.version");
      assertThat(info.group(1)).contains("version=\"" + version + "\"");
    }
  }

  @Test
  void ac21EveryLogLineIsAJsonObjectWithTsLevelAndEvent() throws Exception {
    assumeTrue(E2eCompose.docker(), "needs the Docker CLI");
    // one probe, so that the container has written something besides the start
    assertThat(E2eClient.get("/livez", "/livez", null).status()).isEqualTo(200);
    for (String service : List.of("ova", "ova-idle")) {
      List<String> lines = E2eCompose.logLines(service);
      assertThat(lines).as(service).isNotEmpty();
      for (String line : lines) {
        JsonNode node = E2eClient.JSON.readTree(line);
        assertThat(node.isObject()).as(service + ": " + line).isTrue();
        for (String member : List.of("ts", "level", "event")) {
          assertThat(node.path(member).isString())
              .as(service + " " + member + ": " + line)
              .isTrue();
        }
      }
    }
  }

  @Test
  void ac22IdleMemoryWithMetricsOnStaysWithin256MiB() throws Exception {
    assumeTrue(E2eCompose.docker(), "the idle instance runs in the test environment");
    String readyz =
        setting("E2E_IDLE_URL", "http://localhost:8081").replaceAll("/+$", "") + "/readyz";
    long deadline = System.nanoTime() + Duration.ofMinutes(2).toNanos();
    int status = 0;
    while (System.nanoTime() < deadline) {
      try {
        status = get(readyz).statusCode();
      } catch (IOException e) {
        status = 0;
      }
      if (status == 200) {
        break;
      }
      Thread.sleep(1_000);
    }
    assertThat(status).as("/readyz of the idle OVA").isEqualTo(200);
    Thread.sleep(10_000);
    HttpResponse<String> metrics =
        get(setting("E2E_IDLE_METRICS_URL", "http://localhost:9465/metrics"));
    assertThat(metrics.statusCode()).isEqualTo(200);
    Matcher rss = RSS.matcher(metrics.body());
    assertThat(rss.find()).as("process_resident_memory_bytes").isTrue();
    double bytes = Double.parseDouble(Objects.requireNonNull(rss.group(1)));
    System.out.printf(
        "AC-22: idle RSS of ova-idle %.0f bytes (%.1f MiB)%n", bytes, bytes / 1048576);
    assertThat(bytes).isLessThanOrEqualTo(IDLE_RSS_LIMIT);
  }
}
