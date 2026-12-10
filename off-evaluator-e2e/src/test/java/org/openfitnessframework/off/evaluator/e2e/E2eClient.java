package org.openfitnessframework.off.evaluator.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.Error;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Calls the OVA at {@code BASE_URL} and validates every answer against the OpenAPI document the OVA
 * serves at {@code /openapi.json} (AC-37): status and media type documented for the operation, the
 * body fits the schema, documented headers with a fixed value present.
 */
final class E2eClient {

  static final JsonMapper JSON = JsonMapper.builder().build();
  private static final HttpClient CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
  private static final SchemaRegistry REGISTRY =
      SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);
  private static @Nullable JsonNode document;

  private E2eClient() {}

  /** An answer. */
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

  static String baseUrl() {
    String baseUrl = System.getenv("BASE_URL");
    assertThat(baseUrl).as("BASE_URL (address of the running OVA)").isNotBlank();
    return Objects.requireNonNull(baseUrl).replaceAll("/+$", "");
  }

  static synchronized JsonNode document() {
    if (document == null) {
      Answer answer = raw("GET", "/openapi.json", null, null, null);
      assertThat(answer.status()).isEqualTo(200);
      document = answer.json();
    }
    return Objects.requireNonNull(document);
  }

  static Answer get(String template, String path, @Nullable String token) {
    return call("GET", template, path, token, null, null);
  }

  static Answer post(
      String template,
      String path,
      @Nullable String token,
      @Nullable String contentType,
      byte @Nullable [] body) {
    return call("POST", template, path, token, contentType, body);
  }

  static Answer call(
      String method,
      String template,
      String path,
      @Nullable String token,
      @Nullable String contentType,
      byte @Nullable [] body) {
    Answer answer = raw(method, path, token, contentType, body);
    validate(method, template, answer);
    if (path.startsWith("/v1/") && !path.startsWith("/v1/definitions/")) {
      // PROJ-5 AC-36; the public definition listing may be cached (PROJ-7 AC-10)
      assertThat(answer.header("Cache-Control")).as("AC-36 " + path).isEqualTo("no-store");
    }
    return answer;
  }

  /** Bodies above this size are sent with {@code Expect: 100-continue}. */
  private static final int LARGE_BODY_BYTES = 1024 * 1024;

  private static Answer raw(
      String method,
      String path,
      @Nullable String token,
      @Nullable String contentType,
      byte @Nullable [] body) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create(baseUrl() + path))
            .timeout(Duration.ofMinutes(3))
            .method(
                method,
                body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofByteArray(body));
    if (body != null && body.length > LARGE_BODY_BYTES) {
      // Large bodies ask for 100-continue: the server rejects a body that is too large by its
      // Content-Length without reading it, so the 413 arrives before the upload and is not lost to
      // a connection reset while the client is still sending.
      request.expectContinue(true);
    }
    if (token != null) {
      request.header("Authorization", "Bearer " + token);
    }
    if (contentType != null) {
      request.header("Content-Type", contentType);
    }
    try {
      return new Answer(CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofByteArray()));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private static void validate(String method, String template, Answer answer) {
    JsonNode doc = document();
    String what = method + " " + template + " " + answer.status();
    JsonNode operation = doc.path("paths").path(template).path(method.toLowerCase(Locale.ROOT));
    assertThat(operation.isObject()).as(method + " " + template + " documented").isTrue();
    JsonNode raw = operation.path("responses").path(Integer.toString(answer.status()));
    assertThat(raw.isObject()).as(what + " documented").isTrue();
    String pointer =
        raw.has("$ref")
            ? raw.path("$ref").asString().substring(1)
            : "/paths/"
                + escape(template)
                + "/"
                + method.toLowerCase(Locale.ROOT)
                + "/responses/"
                + answer.status();
    JsonNode response = doc.at(pointer);
    String type = Objects.requireNonNullElse(answer.header("Content-Type"), "");
    String mediaType = type.split(";", 2)[0].strip();
    assertThat(response.path("content").path(mediaType).isObject())
        .as(what + " documents " + mediaType)
        .isTrue();
    ObjectNode schema = (ObjectNode) doc.deepCopy();
    schema.put("$ref", "#" + pointer + "/content/" + escape(mediaType) + "/schema");
    List<Error> errors = REGISTRY.getSchema(schema).validate(answer.json());
    assertThat(errors)
        .as(what + ": " + new String(answer.bytes(), StandardCharsets.UTF_8))
        .isEmpty();
    for (var entry : response.path("headers").properties()) {
      JsonNode header = entry.getValue();
      while (header.has("$ref")) {
        header = doc.at(header.path("$ref").asString().substring(1));
      }
      JsonNode constant = header.path("schema").path("const");
      if (constant.isString()) {
        assertThat(answer.header(entry.getKey()))
            .as(what + " header " + entry.getKey())
            .isEqualTo(constant.asString());
      }
    }
  }

  private static String escape(String segment) {
    return segment.replace("~", "~0").replace("/", "~1");
  }
}
