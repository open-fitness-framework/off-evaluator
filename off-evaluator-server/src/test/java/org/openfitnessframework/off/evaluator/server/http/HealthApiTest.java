package org.openfitnessframework.off.evaluator.server.http;

import static org.assertj.core.api.Assertions.assertThat;

import io.javalin.Javalin;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.evaluator.server.OpenApiValidator;
import org.openfitnessframework.off.evaluator.server.config.HealthSettings;
import org.openfitnessframework.off.evaluator.server.health.ComponentReport;
import org.openfitnessframework.off.evaluator.server.health.HealthReport;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** PROJ-3 AC-1 to AC-5, AC-10, AC-13, EC-1, EC-2: the probes over HTTP. */
class HealthApiTest {

  private static final HttpClient CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
  private static final ComponentReport DB_UP = new ComponentReport("db", true, true, 3, null);
  private static final ComponentReport DB_DOWN =
      new ComponentReport("db", true, false, 0, "connection failed");
  private static final ComponentReport OFC_UP = new ComponentReport("ofc", false, true, 12, null);
  private static final ComponentReport OFC_DOWN =
      new ComponentReport("ofc", false, false, 0, "timeout");
  private static final ComponentReport JWKS_DOWN =
      new ComponentReport("gateway-jwks", false, false, 0, "no current copy");

  // made at test time, not a real secret
  private final String token = "test-health-" + UUID.randomUUID();
  private final AtomicReference<HealthReport> report =
      new AtomicReference<>(new HealthReport(List.of(DB_UP)));
  private Javalin app;

  @BeforeEach
  void start() {
    app = server(token.getBytes(StandardCharsets.UTF_8));
  }

  @AfterEach
  void stop() {
    app.stop();
  }

  private Javalin server(byte[] healthToken) {
    return OvaServer.create(
            0,
            new HealthApi(
                () ->
                    report.get().components().stream()
                        .filter(ComponentReport::critical)
                        .allMatch(ComponentReport::up),
                report::get,
                new HealthSettings(healthToken, "1.2.3", "0123abc"),
                ProblemCatalogue.load()),
            OpenApiDocument.loadAsJson(),
            new SignedInApi(null, null, ProblemCatalogue.load()))
        .start();
  }

  private static HttpResponse<String> get(
      Javalin server, String path, @Nullable String authorization)
      throws IOException, InterruptedException {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path))
            .timeout(Duration.ofSeconds(10));
    if (authorization != null) {
      request.header("Authorization", authorization);
    }
    HttpResponse<String> response =
        CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
    assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
    if (!path.equals("/livez") && !path.equals("/readyz")) {
      OpenApiValidator.validate(
          "GET",
          path,
          response.statusCode(),
          response.headers().firstValue("Content-Type").orElse(""),
          response.body(),
          name -> response.headers().firstValue(name).orElse(null));
    }
    return response;
  }

  private static JsonNode json(HttpResponse<String> response) {
    return JsonMapper.builder().build().readTree(response.body());
  }

  private void assertRefused(HttpResponse<String> response) {
    assertThat(response.statusCode()).isEqualTo(401);
    assertThat(response.headers().firstValue("WWW-Authenticate")).hasValue("Bearer");
    assertThat(json(response).path("code").asString()).isEqualTo("HEALTH_TOKEN_REFUSED");
    assertThat(response.body()).doesNotContain(token).doesNotContain("db");
  }

  @Test
  void ac3WithoutOrWithAWrongTokenIs401WithoutDetails() throws Exception {
    assertRefused(get(app, "/health", null));
    assertRefused(get(app, "/health", "Bearer wrong"));
    assertRefused(get(app, "/health", "Bearer " + token + "x"));
    assertRefused(get(app, "/health", "Bearer "));
    assertRefused(get(app, "/health", "Basic " + token));
    assertRefused(get(app, "/health", token));
  }

  @Test
  void ac4WithTheTokenEveryConfiguredComponentIsListed() throws Exception {
    report.set(new HealthReport(List.of(DB_UP, OFC_UP)));
    HttpResponse<String> response = get(app, "/health", "Bearer " + token);

    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode body = json(response);
    assertThat(body.path("status").asString()).isEqualTo("up");
    // AC-10
    assertThat(body.path("version").asString()).isEqualTo("1.2.3");
    assertThat(body.path("commit").asString()).isEqualTo("0123abc");
    // EC-1: no gateway configured, so no gateway-jwks
    assertThat(body.path("checks").propertyNames()).containsExactly("db", "ofc");
    assertThat(body.at("/checks/db/status").asString()).isEqualTo("up");
    assertThat(body.at("/checks/db/critical").asBoolean()).isTrue();
    assertThat(body.at("/checks/db/latencyMs").asLong()).isEqualTo(3);
    assertThat(body.at("/checks/db").has("error")).isFalse();
    assertThat(body.at("/checks/ofc/critical").asBoolean()).isFalse();
    // AC-13
    assertThat(response.body()).doesNotContain(token);
  }

  @Test
  void theSchemeIsCaseInsensitive() throws Exception {
    assertThat(get(app, "/health", "bearer " + token).statusCode()).isEqualTo(200);
  }

  @Test
  void ac5OnlyANonCriticalComponentDownIsDegradedWith200() throws Exception {
    report.set(new HealthReport(List.of(DB_UP, JWKS_DOWN, OFC_DOWN)));
    HttpResponse<String> health = get(app, "/health", "Bearer " + token);

    assertThat(health.statusCode()).isEqualTo(200);
    JsonNode body = json(health);
    assertThat(body.path("status").asString()).isEqualTo("degraded");
    assertThat(body.at("/checks/ofc/status").asString()).isEqualTo("down");
    assertThat(body.at("/checks/ofc/error").asString()).isEqualTo("timeout");
    assertThat(body.at("/checks/ofc").has("latencyMs")).isFalse();
    assertThat(body.at("/checks/gateway-jwks/error").asString()).isEqualTo("no current copy");
    // AC-7: /readyz stays 200
    assertThat(get(app, "/readyz", null).statusCode()).isEqualTo(200);
  }

  @Test
  void ac5ACriticalComponentDownIsDownWith503AndNotReady() throws Exception {
    report.set(new HealthReport(List.of(DB_DOWN, OFC_UP)));
    HttpResponse<String> health = get(app, "/health", "Bearer " + token);

    assertThat(health.statusCode()).isEqualTo(503);
    assertThat(json(health).path("status").asString()).isEqualTo("down");
    assertThat(json(health).at("/checks/db/error").asString()).isEqualTo("connection failed");

    // AC-1, AC-2: live, not ready, no details
    HttpResponse<String> livez = get(app, "/livez", null);
    HttpResponse<String> readyz = get(app, "/readyz", null);
    assertThat(livez.statusCode()).isEqualTo(200);
    assertThat(livez.body()).isEqualTo("{\"status\":\"up\"}");
    assertThat(readyz.statusCode()).isEqualTo(503);
    assertThat(readyz.body()).isEqualTo("{\"status\":\"down\"}");
  }

  @Test
  void ec2WithoutAUsableTokenHealthIsAlways401() throws Exception {
    Javalin closed = server(new byte[0]);
    try {
      assertRefused(get(closed, "/health", null));
      assertRefused(get(closed, "/health", "Bearer "));
      assertRefused(get(closed, "/health", "Bearer " + token));
      assertThat(get(closed, "/livez", null).statusCode()).isEqualTo(200);
    } finally {
      closed.stop();
    }
  }
}
