package org.openfitnessframework.off.evaluator.server.http;

import static org.assertj.core.api.Assertions.assertThat;

import io.javalin.Javalin;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.evaluator.server.TestDatabase;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class OvaServerTest {

  private static EmbeddedPostgres postgres;
  private static final HttpClient CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  @BeforeAll
  static void startPostgres() throws IOException {
    postgres = EmbeddedPostgres.start();
  }

  @AfterAll
  static void stopPostgres() throws IOException {
    postgres.close();
  }

  private static HttpResponse<String> get(Javalin app, String path)
      throws IOException, InterruptedException {
    return CLIENT.send(
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + app.port() + path))
            .timeout(Duration.ofSeconds(10))
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void readyWhenTheDatabaseAnswers() throws Exception {
    try (DatabaseReadiness readiness = new DatabaseReadiness(TestDatabase.settings(postgres))) {
      Javalin app = OvaServer.create(0, readiness, OpenApiDocument.loadAsJson()).start();
      try {
        HttpResponse<String> livez = get(app, "/livez");
        HttpResponse<String> readyz = get(app, "/readyz");

        assertThat(livez.statusCode()).isEqualTo(200);
        assertThat(livez.body()).isEqualTo("{\"status\":\"up\"}");
        assertThat(readyz.statusCode()).isEqualTo(200);
        assertThat(readyz.body()).isEqualTo("{\"status\":\"up\"}");
        assertThat(readyz.headers().firstValue("Content-Type")).hasValue("application/json");
        assertThat(readyz.headers().firstValue("Cache-Control")).hasValue("no-store");
      } finally {
        app.stop();
      }
    }
  }

  @Test
  void liveButNotReadyWhenTheDatabaseIsUnreachable() throws Exception {
    try (DatabaseReadiness readiness = new DatabaseReadiness(TestDatabase.unreachable())) {
      Javalin app = OvaServer.create(0, readiness, OpenApiDocument.loadAsJson()).start();
      try {
        long start = System.nanoTime();
        HttpResponse<String> readyz = get(app, "/readyz");
        Duration took = Duration.ofNanos(System.nanoTime() - start);
        HttpResponse<String> livez = get(app, "/livez");

        assertThat(livez.statusCode()).isEqualTo(200);
        assertThat(readyz.statusCode()).isEqualTo(503);
        assertThat(readyz.body()).isEqualTo("{\"status\":\"down\"}");
        assertThat(took).isLessThan(Duration.ofSeconds(5));
      } finally {
        app.stop();
      }
    }
  }

  @Test
  void servesTheOpenApiDocumentAsJson() throws Exception {
    Javalin app = OvaServer.create(0, () -> true, OpenApiDocument.loadAsJson()).start();
    try {
      HttpResponse<String> response = get(app, "/openapi.json");

      assertThat(response.statusCode()).isEqualTo(200);
      assertThat(response.headers().firstValue("Content-Type")).hasValue("application/json");
      JsonNode document = JsonMapper.builder().build().readTree(response.body());
      assertThat(document.path("openapi").asString()).startsWith("3.1.");
      assertThat(document.path("paths").propertyNames())
          .containsExactlyInAnyOrder(
              "/livez",
              "/readyz",
              "/health",
              "/openapi.json",
              "/v1/caller",
              "/v1/policies",
              "/v1/policies/drafts",
              "/v1/policies/versions",
              "/v1/policies/sha256/{hex}",
              "/v1/policies/sha256/{hex}/content",
              "/v1/policies/sha256/{hex}/retire",
              "/v1/policies/sha256/{hex}/diff",
              "/v1/definitions/supported",
              "/v1/evaluations",
              "/v1/evaluations:build");
    } finally {
      app.stop();
    }
  }
}
