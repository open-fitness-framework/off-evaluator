package org.openfitnessframework.off.evaluator.server.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.evaluator.server.OpenApiValidator;
import tools.jackson.databind.JsonNode;

/** AC-35, AC-37: one catalogue of problems, the same codes in code, resources and openapi.yaml. */
class ProblemCatalogueTest {

  @Test
  void theCatalogueListsExactlyTheCodesTheCodeUses() {
    ProblemCatalogue catalogue = ProblemCatalogue.load();
    assertThat(catalogue.all().keySet())
        .containsExactlyInAnyOrderElementsOf(
            Arrays.stream(ProblemCode.values()).map(Enum::name).toList());
    for (ProblemCode code : ProblemCode.values()) {
      ProblemCatalogue.Entry entry = catalogue.entry(code);
      assertThat(entry.type())
          .isEqualTo("https://open-fitness-framework.org/ova/problems/" + code.kebab());
      assertThat(entry.status()).isBetween(400, 599);
      assertThat(entry.title()).isNotBlank();
      assertThat(entry.detail()).isNotBlank().endsWith(".");
    }
    assertThat(catalogue.entry(ProblemCode.ROLE_MISSING).status()).isEqualTo(403);
  }

  @Test
  void openApiListsEveryProblemCode() {
    JsonNode codes = OpenApiValidator.document().at("/components/schemas/ProblemCode/enum");
    List<String> documented = new ArrayList<>();
    codes.forEach(c -> documented.add(c.asString()));
    assertThat(documented)
        .containsExactlyInAnyOrderElementsOf(
            Arrays.stream(ProblemCode.values()).map(Enum::name).toList());
  }

  @Test
  void openApiDescribesEverySignedInEndpointWithTheBearerScheme() {
    JsonNode document = OpenApiValidator.document();
    assertThat(document.at("/components/securitySchemes/gateway/scheme").asString())
        .isEqualTo("bearer");
    assertThat(document.at("/security/0").has("gateway")).isTrue();
    for (String path :
        List.of(
            "/v1/caller",
            "/v1/policies",
            "/v1/policies/versions",
            "/v1/policies/sha256/{hex}",
            "/v1/policies/sha256/{hex}/content",
            "/v1/policies/sha256/{hex}/retire",
            "/v1/policies/sha256/{hex}/diff")) {
      JsonNode item = document.path("paths").path(path);
      assertThat(item.isObject()).as(path).isTrue();
      item.properties()
          .forEach(operation -> {
            if (operation.getKey().equals("parameters")) {
              return;
            }
            JsonNode responses = operation.getValue().path("responses");
            assertThat(responses.has("401")).as(path + " " + operation.getKey()).isTrue();
            assertThat(responses.has("503")).as(path + " " + operation.getKey()).isTrue();
            assertThat(operation.getValue().has("security")).isFalse();
          });
    }
  }

  @Test
  void theValidatorRefusesAnswersTheDocumentDoesNotDescribe() {
    assertThatThrownBy(() ->
            OpenApiValidator.validate(
                "GET", "/v1/caller", 200, "application/json", "{\"sub\":\"a\"}", h -> null))
        .isInstanceOf(AssertionError.class);
    assertThatThrownBy(() ->
            OpenApiValidator.validate(
                "GET", "/v1/caller", 418, "application/json", "{}", h -> null))
        .isInstanceOf(AssertionError.class);
    assertThatThrownBy(() ->
            OpenApiValidator.validate(
                "GET",
                "/v1/caller",
                200,
                "application/json",
                "{\"sub\":\"a\",\"organisation\":\"o\",\"roles\":{\"evaluate\":true,\"policyAdmin\":false}}",
                h -> null))
        .as("Cache-Control: no-store is required")
        .isInstanceOf(AssertionError.class);
  }

  @Test
  void codesInKebabCase() {
    assertThat(ProblemCode.GATEWAY_JWKS_UNAVAILABLE.kebab()).isEqualTo("gateway-jwks-unavailable");
  }
}
