package org.openfitnessframework.off.evaluator.server.http;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

/** The hand-written OpenAPI 3.1 document from resources, converted to JSON once. */
public final class OpenApiDocument {

  /** Classpath resource of the document. */
  static final String RESOURCE = "/openapi/openapi.yaml";

  private OpenApiDocument() {}

  /**
   * Loads the document and returns it as JSON.
   *
   * @return UTF-8 JSON bytes of the document
   */
  public static byte[] loadAsJson() {
    try (InputStream in = OpenApiDocument.class.getResourceAsStream(RESOURCE)) {
      if (in == null) {
        throw new IllegalStateException("OpenAPI document missing: " + RESOURCE);
      }
      JsonNode document = YAMLMapper.builder().build().readTree(in);
      return JsonMapper.builder().build().writeValueAsBytes(document);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
