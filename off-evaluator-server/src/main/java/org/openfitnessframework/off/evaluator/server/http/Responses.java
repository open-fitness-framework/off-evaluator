package org.openfitnessframework.off.evaluator.server.http;

import io.javalin.http.Context;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Writes JSON answers and problem details. */
final class Responses {

  static final JsonMapper JSON = JsonMapper.builder().build();
  static final String APPLICATION_JSON = "application/json";
  static final String PROBLEM_JSON = "application/problem+json";

  /** Request attribute with the code of the problem answered, for the evaluation log line. */
  static final String PROBLEM_ATTRIBUTE = "ova.problem";

  private final ProblemCatalogue catalogue;

  Responses(ProblemCatalogue catalogue) {
    this.catalogue = catalogue;
  }

  static void json(Context ctx, int status, JsonNode body) {
    ctx.status(status).contentType(APPLICATION_JSON).result(JSON.writeValueAsBytes(body));
  }

  void problem(Context ctx, ProblemCode code) {
    problem(ctx, code, extra -> {});
  }

  /**
   * Answers with a problem from the catalogue; {@code extras} adds members that help the caller.
   */
  void problem(Context ctx, ProblemCode code, Consumer<ObjectNode> extras) {
    ProblemCatalogue.Entry entry = catalogue.entry(code);
    problem(ctx, code, entry.status(), entry.detail(), extras);
  }

  /**
   * Answers with a problem from the catalogue with another status or detail than the catalogue's,
   * where one code serves two endpoints (PROJ-11: {@code POLICY_NOT_FOUND} is 422 in a build) or
   * the detail names what was asked ({@code PROFILE_NOT_FOUND}).
   */
  void problem(
      Context ctx, ProblemCode code, int status, String detail, Consumer<ObjectNode> extras) {
    ProblemCatalogue.Entry entry = catalogue.entry(code);
    ObjectNode body = JSON.createObjectNode();
    body.put("type", entry.type());
    body.put("title", entry.title());
    body.put("status", status);
    body.put("detail", detail);
    body.put("code", code.name());
    extras.accept(body);
    ctx.attribute(PROBLEM_ATTRIBUTE, code.name());
    ctx.status(status).contentType(PROBLEM_JSON).result(JSON.writeValueAsBytes(body));
  }

  /**
   * The catalogue entry of a code.
   *
   * @param code the code
   * @return its entry
   */
  ProblemCatalogue.Entry entry(ProblemCode code) {
    return catalogue.entry(code);
  }
}
