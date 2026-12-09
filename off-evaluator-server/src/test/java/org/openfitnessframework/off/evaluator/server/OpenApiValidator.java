package org.openfitnessframework.off.evaluator.server;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.util.List;
import java.util.Locale;
import org.openfitnessframework.off.evaluator.server.http.OpenApiDocument;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Validates answers against {@code openapi.yaml}: the status and content type are documented for
 * the operation, the body fits the schema, and documented headers with a fixed value are present.
 */
public final class OpenApiValidator {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final JsonNode DOCUMENT = JSON.readTree(OpenApiDocument.loadAsJson());
  private static final SchemaRegistry REGISTRY =
      SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);

  private OpenApiValidator() {}

  public static JsonNode document() {
    return DOCUMENT;
  }

  /**
   * Validates one answer.
   *
   * @param method e.g. {@code GET}
   * @param pathTemplate e.g. {@code /v1/policies/sha256/{hex}}
   * @param status the HTTP status
   * @param contentType the {@code Content-Type} header
   * @param body the body
   * @param header reads a response header by name, {@code null} if absent
   */
  public static void validate(
      String method,
      String pathTemplate,
      int status,
      String contentType,
      String body,
      java.util.function.Function<String, @org.jspecify.annotations.Nullable String> header) {
    JsonNode operation =
        DOCUMENT.path("paths").path(pathTemplate).path(method.toLowerCase(Locale.ROOT));
    assertThat(operation.isObject()).as(method + " " + pathTemplate + " documented").isTrue();
    JsonNode response = resolve(operation.path("responses").path(Integer.toString(status)));
    assertThat(response.isObject())
        .as(method + " " + pathTemplate + " documents status " + status)
        .isTrue();
    String mediaType = contentType.split(";", 2)[0].strip();
    JsonNode content = response.path("content").path(mediaType);
    assertThat(content.isObject())
        .as(method + " " + pathTemplate + " " + status + " documents " + mediaType)
        .isTrue();
    String pointer =
        pointerOf(operation, pathTemplate, method, status)
            + "/content/"
            + escape(mediaType)
            + "/schema";
    ObjectNode schema = (ObjectNode) DOCUMENT.deepCopy();
    schema.put("$ref", "#" + pointer);
    Schema validator = REGISTRY.getSchema(schema);
    List<Error> errors = validator.validate(JSON.readTree(body));
    assertThat(errors).as(method + " " + pathTemplate + " " + status + ": " + body).isEmpty();
    for (var entry : response.path("headers").properties()) {
      JsonNode h = resolve(entry.getValue());
      JsonNode constant = h.path("schema").path("const");
      if (constant.isString()) {
        assertThat(header.apply(entry.getKey()))
            .as(method + " " + pathTemplate + " " + status + " header " + entry.getKey())
            .isEqualTo(constant.asString());
      }
    }
  }

  private static String pointerOf(
      JsonNode operation, String pathTemplate, String method, int status) {
    JsonNode raw = operation.path("responses").path(Integer.toString(status));
    if (raw.has("$ref")) {
      return raw.path("$ref").asString().substring(1);
    }
    return "/paths/"
        + escape(pathTemplate)
        + "/"
        + method.toLowerCase(Locale.ROOT)
        + "/responses/"
        + status;
  }

  private static JsonNode resolve(JsonNode node) {
    JsonNode current = node;
    while (current.has("$ref")) {
      current = DOCUMENT.at(current.path("$ref").asString().substring(1));
    }
    return current;
  }

  private static String escape(String segment) {
    return segment.replace("~", "~0").replace("/", "~1");
  }
}
