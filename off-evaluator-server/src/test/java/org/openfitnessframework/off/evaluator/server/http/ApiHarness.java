package org.openfitnessframework.off.evaluator.server.http;

import static org.assertj.core.api.Assertions.assertThat;

import io.javalin.Javalin;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.evaluator.server.OpenApiValidator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Calls a running server and validates every answer against {@code openapi.yaml}. */
final class ApiHarness {

  static final JsonMapper JSON = JsonMapper.builder().build();
  private static final HttpClient CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  private final Javalin app;

  ApiHarness(Javalin app) {
    this.app = app;
  }

  /** An answer with its body as bytes and, if JSON, parsed. */
  record Answer(HttpResponse<byte[]> response) {
    int status() {
      return response.statusCode();
    }

    @Nullable String header(String name) {
      return response.headers().firstValue(name).orElse(null);
    }

    byte[] bytes() {
      return response.body();
    }

    JsonNode json() {
      return JSON.readTree(response.body());
    }

    String code() {
      return json().path("code").asString();
    }
  }

  Answer get(String template, String path, @Nullable String token) {
    return send("GET", template, path, token, null, null);
  }

  Answer post(
      String template,
      String path,
      @Nullable String token,
      @Nullable String contentType,
      byte @Nullable [] body) {
    return send(
        "POST",
        template,
        path,
        token,
        contentType,
        body == null ? null : () -> HttpRequest.BodyPublishers.ofByteArray(body));
  }

  /** Posts a body without {@code Content-Length} (chunked). */
  Answer postChunked(String template, String path, @Nullable String token, byte[] body) {
    return send(
        "POST",
        template,
        path,
        token,
        "application/json",
        () -> HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(body)));
  }

  Answer send(
      String method,
      String template,
      String path,
      @Nullable String token,
      @Nullable String contentType,
      @Nullable Supplier<HttpRequest.BodyPublisher> body) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + app.port() + path))
            .timeout(Duration.ofSeconds(30))
            .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : body.get());
    if (token != null) {
      request.header("Authorization", "Bearer " + token);
    }
    if (contentType != null) {
      request.header("Content-Type", contentType);
    }
    HttpResponse<byte[]> response;
    try {
      response = CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
    Answer answer = new Answer(response);
    String type = answer.header("Content-Type");
    assertThat(type).as(method + " " + path + " has a content type").isNotNull();
    OpenApiValidator.validate(
        method,
        template,
        answer.status(),
        java.util.Objects.requireNonNull(type),
        new String(answer.bytes(), java.nio.charset.StandardCharsets.UTF_8),
        answer::header);
    if (path.startsWith("/v1/") && !path.startsWith("/v1/definitions/")) {
      assertThat(answer.header("Cache-Control")).as("AC-36 " + path).isEqualTo("no-store");
    }
    return answer;
  }
}
