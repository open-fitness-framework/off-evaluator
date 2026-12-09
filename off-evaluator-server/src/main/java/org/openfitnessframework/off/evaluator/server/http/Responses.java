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
    ObjectNode body = JSON.createObjectNode();
    body.put("type", entry.type());
    body.put("title", entry.title());
    body.put("status", entry.status());
    body.put("detail", entry.detail());
    body.put("code", code.name());
    extras.accept(body);
    ctx.attribute(PROBLEM_ATTRIBUTE, code.name());
    ctx.status(entry.status()).contentType(PROBLEM_JSON).result(JSON.writeValueAsBytes(body));
  }
}
