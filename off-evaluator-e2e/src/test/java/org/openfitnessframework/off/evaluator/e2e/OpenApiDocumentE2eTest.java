package org.openfitnessframework.off.evaluator.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** {@code /openapi.json} of the running OVA at {@code BASE_URL} is a valid OpenAPI 3.1 document. */
class OpenApiDocumentE2eTest {

  /** OpenAPI 3.1 meta-schema, vendored from spec.openapis.org (Apache License 2.0). */
  private static final String OAS_31_SCHEMA = "/openapi/oas-3.1-schema-2025-09-15.json";

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Test
  void servesAValidOpenApi31Document() throws IOException, InterruptedException {
    HttpResponse<String> response = get("/openapi.json");

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("Content-Type"))
        .hasValueSatisfying(type -> assertThat(type).startsWith("application/json"));
    JsonNode document = JSON.readTree(response.body());
    assertThat(document.path("openapi").asString()).matches("3\\.1\\.\\d+");

    List<Error> errors = oas31Schema().validate(document);
    assertThat(errors).as("violations of the OpenAPI 3.1 schema").isEmpty();
  }

  @Test
  void documentsTheProbesItServes() throws IOException, InterruptedException {
    JsonNode paths = JSON.readTree(get("/openapi.json").body()).path("paths");

    for (String path : List.of("/livez", "/readyz")) {
      assertThat(paths.has(path)).as(path + " documented").isTrue();
      HttpResponse<String> response = get(path);
      assertThat(response.statusCode()).as(path).isEqualTo(200);
      assertThat(paths.path(path).path("get").path("responses").has("200")).isTrue();
    }
  }

  private static Schema oas31Schema() throws IOException {
    try (InputStream in =
        Objects.requireNonNull(
            OpenApiDocumentE2eTest.class.getResourceAsStream(OAS_31_SCHEMA), OAS_31_SCHEMA)) {
      return SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
          .getSchema(JSON.readTree(in));
    }
  }

  private static HttpResponse<String> get(String path) throws IOException, InterruptedException {
    String baseUrl = System.getenv("BASE_URL");
    assertThat(baseUrl).as("BASE_URL (address of the running OVA)").isNotBlank();
    URI uri = URI.create(Objects.requireNonNull(baseUrl).replaceAll("/+$", "") + path);
    try (HttpClient client =
        HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()) {
      return client.send(
          HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30)).build(),
          HttpResponse.BodyHandlers.ofString());
    }
  }
}
