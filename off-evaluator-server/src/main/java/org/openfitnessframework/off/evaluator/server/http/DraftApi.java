package org.openfitnessframework.off.evaluator.server.http;

import io.javalin.http.Context;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.Objects;
import org.openfitnessframework.off.evaluator.policy.DraftIssue;
import org.openfitnessframework.off.evaluator.policy.DraftNote;
import org.openfitnessframework.off.evaluator.policy.DraftOutcome;
import org.openfitnessframework.off.evaluator.policy.DraftViolation;
import org.openfitnessframework.off.evaluator.policy.PolicyDrafts;
import org.openfitnessframework.off.evaluator.server.gateway.Caller;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The work of {@code POST /v1/policies/drafts} after sign-in and the role check (PROJ-8): reads the
 * body, asks the core for a draft and translates the outcome. Stores nothing.
 */
public final class DraftApi {

  /** Most bytes of a draft request body: 1 MiB (AC-3). */
  static final int MAX_BODY_BYTES = 1024 * 1024;

  private static final Logger LOG = LoggerFactory.getLogger(DraftApi.class);

  private final PolicyDrafts drafts;

  /**
   * Creates the API.
   *
   * @param drafts the core's policy drafts
   */
  public DraftApi(PolicyDrafts drafts) {
    this.drafts = Objects.requireNonNull(drafts, "drafts");
  }

  /** Builds a draft for a caller with the role {@code ova:policy-admin}. */
  void draft(Context ctx, Caller caller, Responses responses)
      throws IOException, InterruptedException {
    long start = System.nanoTime();
    String type = ctx.header("Content-Type");
    String mediaType = type == null ? "" : type.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
    if (!mediaType.equals(Responses.APPLICATION_JSON)) {
      responses.problem(ctx, ProblemCode.UNSUPPORTED_MEDIA_TYPE);
      log(0, 0, 0, ProblemCode.UNSUPPORTED_MEDIA_TYPE.name(), start);
      return;
    }
    byte[] body;
    if (ctx.req().getContentLengthLong() > MAX_BODY_BYTES) {
      body = null;
    } else {
      try (InputStream in = ctx.req().getInputStream()) {
        body = in.readNBytes(MAX_BODY_BYTES + 1);
      }
    }
    if (body == null || body.length > MAX_BODY_BYTES) {
      // the rest of the body is not read; the caller must not reuse the connection
      ctx.header("Connection", "close");
      responses.problem(ctx, ProblemCode.DRAFT_TOO_LARGE);
      log(0, 0, 0, ProblemCode.DRAFT_TOO_LARGE.name(), start);
      return;
    }
    DraftOutcome outcome = drafts.draft(caller.organisation(), body);
    switch (outcome) {
      case DraftOutcome.InvalidRequest invalid ->
          responses.problem(
              ctx,
              ProblemCode.DRAFT_REQUEST_INVALID,
              p -> p.set("violations", violations(invalid)));
      case DraftOutcome.BaseNotFound notFound ->
          responses.problem(ctx, ProblemCode.POLICY_NOT_FOUND);
      case DraftOutcome.Failed failed ->
          responses.problem(ctx, ProblemCode.DRAFT_FAILED, p -> p.set("issues", issues(failed)));
      case DraftOutcome.PolicyInvalid invalid ->
          responses.problem(
              ctx,
              ProblemCode.POLICY_INVALID,
              p -> p.set("violations", PolicyJson.violations(invalid.violations())));
      case DraftOutcome.Drafted drafted -> Responses.json(ctx, 200, answer(drafted));
    }
    String problem = ctx.attribute(Responses.PROBLEM_ATTRIBUTE);
    int keys = outcome instanceof DraftOutcome.Drafted d ? d.keys() : 0;
    int notes = outcome instanceof DraftOutcome.Drafted d ? d.notes().size() : 0;
    log(outcome.issuers(), keys, notes, problem == null ? "draft" : problem, start);
  }

  private static void log(int issuers, int keys, int notes, String outcome, long start) {
    LOG.info(
        "policy draft issuers={} keys={} notes={} outcome={} durationMs={}",
        issuers,
        keys,
        notes,
        outcome,
        (System.nanoTime() - start) / 1_000_000);
  }

  static ObjectNode answer(DraftOutcome.Drafted drafted) {
    ObjectNode body = Responses.JSON.createObjectNode();
    body.set("policy", Responses.JSON.readTree(drafted.policy()));
    ArrayNode notes = body.putArray("notes");
    for (DraftNote note : drafted.notes()) {
      ObjectNode n = notes.addObject();
      String issuer = note.issuer();
      if (issuer != null) {
        n.put("issuer", issuer);
      }
      n.put("code", note.code().name());
      String kid = note.kid();
      if (kid != null) {
        n.put("kid", kid);
      }
      Integer position = note.position();
      if (position != null) {
        n.put("position", position.intValue());
      }
      var definition = note.definition();
      if (definition != null) {
        ObjectNode d = n.putObject("definition");
        d.put("id", definition.id());
        ObjectNode digest = d.putObject("digest");
        digest.put("algorithm", definition.digest().algorithm());
        digest.put("value", definition.digest().value());
      }
    }
    var diff = drafted.diff();
    if (diff == null) {
      body.putNull("diff");
    } else {
      body.set("diff", PolicyJson.diff(diff));
    }
    return body;
  }

  private static ArrayNode violations(DraftOutcome.InvalidRequest invalid) {
    ArrayNode array = Responses.JSON.createArrayNode();
    for (DraftViolation v : invalid.violations()) {
      ObjectNode node = array.addObject();
      node.put("pointer", v.pointer());
      node.put("code", v.code());
    }
    return array;
  }

  private static ArrayNode issues(DraftOutcome.Failed failed) {
    ArrayNode array = Responses.JSON.createArrayNode();
    for (DraftIssue issue : failed.issues()) {
      ObjectNode node = array.addObject();
      node.put("issuer", issue.issuer());
      node.put("code", issue.code().name());
      String cause = issue.cause();
      if (cause != null) {
        node.put("cause", cause);
      }
      Integer status = issue.status();
      if (status != null) {
        node.put("status", status.intValue());
      }
      String kid = issue.kid();
      if (kid != null) {
        node.put("kid", kid);
      }
    }
    return array;
  }
}
