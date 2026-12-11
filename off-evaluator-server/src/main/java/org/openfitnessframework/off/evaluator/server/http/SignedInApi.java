package org.openfitnessframework.off.evaluator.server.http;

import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;
import io.javalin.http.Handler;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.evaluator.definition.SupportedSet;
import org.openfitnessframework.off.evaluator.policy.AddResult;
import org.openfitnessframework.off.evaluator.policy.DiffResult;
import org.openfitnessframework.off.evaluator.policy.Page;
import org.openfitnessframework.off.evaluator.policy.PolicyKind;
import org.openfitnessframework.off.evaluator.policy.PolicyStore;
import org.openfitnessframework.off.evaluator.policy.PolicySummary;
import org.openfitnessframework.off.evaluator.policy.PolicyVersion;
import org.openfitnessframework.off.evaluator.policy.RetireResult;
import org.openfitnessframework.off.evaluator.policy.StoreInput;
import org.openfitnessframework.off.evaluator.policy.StoreUnavailableException;
import org.openfitnessframework.off.evaluator.policy.StoredPolicy;
import org.openfitnessframework.off.evaluator.server.gateway.Authentication;
import org.openfitnessframework.off.evaluator.server.gateway.Caller;
import org.openfitnessframework.off.evaluator.server.gateway.TokenVerifier;
import org.openfitnessframework.off.evaluator.server.metrics.OvaMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The signed-in API under {@code /v1/} (PROJ-5): {@code GET /v1/caller} and the policy
 * administration endpoints. Every answer carries {@code Cache-Control: no-store}; every call works
 * only on the organisation of the token.
 */
public final class SignedInApi {

  /** Seconds in {@code Retry-After} when the gateway JWKS is unavailable. */
  static final String RETRY_AFTER_JWKS = "30";

  /** Seconds in {@code Retry-After} when the policy store is unavailable. */
  static final String RETRY_AFTER_STORE = "5";

  /** Default page size. */
  static final int DEFAULT_LIMIT = 100;

  /** Largest page size. */
  static final int MAX_LIMIT = 1000;

  private static final Pattern HEX = Pattern.compile("[0-9a-f]{64}");
  private static final Pattern LIMIT = Pattern.compile("[0-9]{1,4}");
  private static final Pattern POSITION = Pattern.compile("[1-9][0-9]{0,17}");
  private static final Logger LOG = LoggerFactory.getLogger(SignedInApi.class);

  /** Request attribute with the caller whose token was accepted. */
  static final String CALLER_ATTRIBUTE = "ova.caller";

  /** Request attribute with the digest of the version a policy change concerns, when known. */
  static final String DIGEST_ATTRIBUTE = "ova.digest";

  /** Request attribute set when a policy change changed the store. */
  static final String CHANGED_ATTRIBUTE = "ova.changed";

  private final @Nullable TokenVerifier verifier;
  private final @Nullable PolicyStore store;
  private final Responses responses;
  private final @Nullable EvaluationApi evaluation;
  private final @Nullable DraftApi drafts;
  private final @Nullable BuildApi builds;
  private volatile @Nullable OvaMetrics metrics;

  /**
   * Creates the API without evaluations: the listing is empty and {@code POST /v1/evaluations}
   * answers {@code 500} after sign-in.
   *
   * @param verifier checks gateway tokens; {@code null} without a configured gateway
   * @param store the policy store; may be {@code null} only without a verifier
   * @param catalogue the problem catalogue
   */
  public SignedInApi(
      @Nullable TokenVerifier verifier, @Nullable PolicyStore store, ProblemCatalogue catalogue) {
    this(verifier, store, catalogue, null);
  }

  /**
   * Creates the API.
   *
   * @param verifier checks gateway tokens; {@code null} without a configured gateway, then every
   *     signed-in endpoint answers {@code 503 GATEWAY_NOT_CONFIGURED}
   * @param store the policy store; may be {@code null} only without a verifier
   * @param catalogue the problem catalogue
   * @param evaluation the evaluation endpoints (PROJ-7)
   */
  public SignedInApi(
      @Nullable TokenVerifier verifier,
      @Nullable PolicyStore store,
      ProblemCatalogue catalogue,
      @Nullable EvaluationApi evaluation) {
    this(verifier, store, catalogue, evaluation, null);
  }

  /**
   * Creates the API with policy drafts.
   *
   * @param verifier checks gateway tokens; {@code null} without a configured gateway, then every
   *     signed-in endpoint answers {@code 503 GATEWAY_NOT_CONFIGURED}
   * @param store the policy store; may be {@code null} only without a verifier
   * @param catalogue the problem catalogue
   * @param evaluation the evaluation endpoints (PROJ-7)
   * @param drafts the policy drafts (PROJ-8); without them {@code POST /v1/policies/drafts} answers
   *     {@code 500} after sign-in
   */
  public SignedInApi(
      @Nullable TokenVerifier verifier,
      @Nullable PolicyStore store,
      ProblemCatalogue catalogue,
      @Nullable EvaluationApi evaluation,
      @Nullable DraftApi drafts) {
    this(verifier, store, catalogue, evaluation, drafts, null);
  }

  /**
   * Creates the API with request building.
   *
   * @param verifier checks gateway tokens; {@code null} without a configured gateway, then every
   *     signed-in endpoint answers {@code 503 GATEWAY_NOT_CONFIGURED}
   * @param store the policy store; may be {@code null} only without a verifier
   * @param catalogue the problem catalogue
   * @param evaluation the evaluation endpoints (PROJ-7)
   * @param drafts the policy drafts (PROJ-8)
   * @param builds request building (PROJ-11); without it {@code POST /v1/evaluations:build} answers
   *     {@code 500} after sign-in
   */
  public SignedInApi(
      @Nullable TokenVerifier verifier,
      @Nullable PolicyStore store,
      ProblemCatalogue catalogue,
      @Nullable EvaluationApi evaluation,
      @Nullable DraftApi drafts,
      @Nullable BuildApi builds) {
    if (verifier != null && store == null) {
      throw new IllegalArgumentException("a configured gateway needs the policy store");
    }
    this.verifier = verifier;
    this.store = store;
    this.responses = new Responses(Objects.requireNonNull(catalogue, "catalogue"));
    this.evaluation = evaluation;
    this.drafts = drafts;
    this.builds = builds;
  }

  /** A handler for a request with a valid token. */
  @FunctionalInterface
  interface CallerHandler {
    void handle(Context ctx, Caller caller) throws Exception;
  }

  /**
   * Registers the routes.
   *
   * @param routes Javalin's routes
   */
  public void register(RoutesConfig routes) {
    register(routes, null);
  }

  /**
   * Registers the routes and counts policy changes in the metrics (PROJ-13).
   *
   * @param routes Javalin's routes
   * @param metrics the metrics, {@code null} for none
   */
  public void register(RoutesConfig routes, @Nullable OvaMetrics metrics) {
    this.metrics = metrics;
    routes.get("/v1/caller", signedIn(this::caller));
    routes.get("/v1/policies", reading(this::listPolicies));
    routes.post("/v1/policies", changing(PUBLISHED, administering(this::publish)));
    routes.post("/v1/policies/drafts", administering(this::draft));
    routes.get("/v1/policies/versions", reading(this::listVersions));
    routes.get("/v1/policies/sha256/{hex}", reading(this::version));
    routes.get("/v1/policies/sha256/{hex}/content", reading(this::content));
    routes.post("/v1/policies/sha256/{hex}/retire", changing(RETIRED, administering(this::retire)));
    routes.get("/v1/policies/sha256/{hex}/diff", reading(this::diffStored));
    routes.post("/v1/policies/sha256/{hex}/diff", reading(this::diffCandidate));
    SupportedSet definitions = evaluation == null ? SupportedSet.empty() : evaluation.definitions();
    routes.get("/v1/definitions/supported", ctx -> EvaluationApi.listing(ctx, definitions));
    Handler evaluate = evaluating(this::evaluate);
    routes.post(
        "/v1/evaluations",
        ctx -> {
          evaluate.handle(ctx);
          String problem = ctx.attribute(Responses.PROBLEM_ATTRIBUTE);
          if (problem != null) {
            LOG.atInfo().setMessage("evaluation.refused").addKeyValue("code", problem).log();
          }
        });
    Handler build = evaluating(this::build);
    routes.post(
        "/v1/evaluations:build",
        ctx -> {
          build.handle(ctx);
          String problem = ctx.attribute(Responses.PROBLEM_ATTRIBUTE);
          if (problem != null) {
            LOG.atInfo().setMessage("build.refused").addKeyValue("code", problem).log();
          }
        });
  }

  private void build(Context ctx, Caller caller) throws InterruptedException {
    BuildApi api = builds;
    if (api == null) {
      responses.problem(ctx, ProblemCode.INTERNAL_ERROR);
      return;
    }
    api.build(ctx, caller, responses);
  }

  private void evaluate(Context ctx, Caller caller) throws InterruptedException {
    EvaluationApi api = evaluation;
    if (api == null) {
      responses.problem(ctx, ProblemCode.INTERNAL_ERROR);
      return;
    }
    api.evaluate(ctx, caller, responses);
  }

  private void draft(Context ctx, Caller caller) throws IOException, InterruptedException {
    DraftApi api = drafts;
    if (api == null) {
      responses.problem(ctx, ProblemCode.INTERNAL_ERROR);
      return;
    }
    api.draft(ctx, caller, responses);
  }

  /** Answers an unexpected error of a signed-in call. */
  void internalError(Context ctx) {
    ctx.header("Cache-Control", "no-store");
    responses.problem(ctx, ProblemCode.INTERNAL_ERROR);
  }

  // --- sign-in and permissions -----------------------------------------------------------------

  private Handler signedIn(CallerHandler handler) {
    return ctx -> {
      ctx.header("Cache-Control", "no-store");
      TokenVerifier tokens = verifier;
      if (tokens == null) {
        responses.problem(ctx, ProblemCode.GATEWAY_NOT_CONFIGURED);
        return;
      }
      switch (tokens.authenticate(ctx.header("Authorization"))) {
        case Authentication.Refused refused -> {
          ctx.header("WWW-Authenticate", "Bearer");
          responses.problem(ctx, ProblemCode.AUTHENTICATION_FAILED);
        }
        case Authentication.KeysUnavailable unavailable -> {
          ctx.header("Retry-After", RETRY_AFTER_JWKS);
          responses.problem(ctx, ProblemCode.GATEWAY_JWKS_UNAVAILABLE);
        }
        case Authentication.Authenticated authenticated -> {
          ctx.attribute(CALLER_ATTRIBUTE, authenticated.caller());
          try {
            handler.handle(ctx, authenticated.caller());
          } catch (StoreUnavailableException e) {
            LOG.atWarn()
                .setMessage("store.unavailable")
                .addKeyValue("sqlState", e.sqlState())
                .log();
            ctx.header("Retry-After", RETRY_AFTER_STORE);
            responses.problem(ctx, ProblemCode.STORE_UNAVAILABLE);
          }
        }
      }
    };
  }

  /** Policy change actions (AC-6). */
  static final String PUBLISHED = "published";

  static final String RETIRED = "retired";

  /**
   * Logs {@code policy.change} for a call whose token was accepted, whatever the outcome (AC-6):
   * the only event with {@code sub}.
   */
  private Handler changing(String action, Handler handler) {
    return ctx -> {
      boolean completed = false;
      try {
        handler.handle(ctx);
        completed = true;
      } finally {
        policyChange(ctx, action, completed);
      }
    };
  }

  private void policyChange(Context ctx, String action, boolean completed) {
    Caller caller = ctx.attribute(CALLER_ATTRIBUTE);
    if (caller == null) {
      return;
    }
    String code =
        completed ? ctx.attribute(Responses.PROBLEM_ATTRIBUTE) : ProblemCode.INTERNAL_ERROR.name();
    String result =
        code != null
            ? "refused"
            : Boolean.TRUE.equals(ctx.attribute(CHANGED_ATTRIBUTE)) ? "changed" : "unchanged";
    var event =
        LOG.atInfo()
            .setMessage("policy.change")
            .addKeyValue("action", action)
            .addKeyValue("result", result);
    if (code != null) {
      event = event.addKeyValue("code", code);
    }
    String digest = ctx.attribute(DIGEST_ATTRIBUTE);
    if (digest != null) {
      event = event.addKeyValue("digest", digest);
    }
    event.addKeyValue("sub", caller.sub()).log();
    OvaMetrics m = metrics;
    if (m != null) {
      m.policyChange(action, result, code);
    }
  }

  private Handler reading(CallerHandler handler) {
    return signedIn((ctx, caller) -> {
      if (!caller.mayRead()) {
        responses.problem(ctx, ProblemCode.ROLE_MISSING);
        return;
      }
      handler.handle(ctx, caller);
    });
  }

  private Handler evaluating(CallerHandler handler) {
    return signedIn((ctx, caller) -> {
      if (!caller.evaluator()) {
        responses.problem(ctx, ProblemCode.ROLE_MISSING);
        return;
      }
      handler.handle(ctx, caller);
    });
  }

  private Handler administering(CallerHandler handler) {
    return signedIn((ctx, caller) -> {
      if (!caller.policyAdmin()) {
        responses.problem(ctx, ProblemCode.ROLE_MISSING);
        return;
      }
      handler.handle(ctx, caller);
    });
  }

  private PolicyStore store() {
    return Objects.requireNonNull(store, "store");
  }

  // --- endpoints -------------------------------------------------------------------------------

  private void caller(Context ctx, Caller caller) {
    ObjectNode body = Responses.JSON.createObjectNode();
    body.put("sub", caller.sub());
    body.put("organisation", caller.organisation());
    ObjectNode roles = body.putObject("roles");
    roles.put("evaluate", caller.evaluator());
    roles.put("policyAdmin", caller.policyAdmin());
    Responses.json(ctx, 200, body);
  }

  private void listPolicies(Context ctx, Caller caller) {
    Optional<Integer> limit = limit(ctx);
    if (limit.isEmpty()) {
      return;
    }
    String query = Cursor.fingerprint();
    String after = null;
    String cursor = ctx.queryParam("cursor");
    if (cursor != null) {
      Optional<String> position = Cursor.decode(cursor, Cursor.POLICIES, query);
      if (position.isEmpty()) {
        responses.problem(ctx, ProblemCode.INVALID_CURSOR);
        return;
      }
      after = position.get();
    }
    Page<PolicySummary, String> page = store().policies(caller.organisation(), after, limit.get());
    ObjectNode body = Responses.JSON.createObjectNode();
    ArrayNode items = body.putArray("items");
    page.items().forEach(summary -> items.add(PolicyJson.summary(summary)));
    String next = page.next();
    if (next != null) {
      body.put("next", Cursor.encode(Cursor.POLICIES, query, next));
    }
    Responses.json(ctx, 200, body);
  }

  private void listVersions(Context ctx, Caller caller) {
    String id = ctx.queryParam("id");
    if (id == null) {
      responses.problem(ctx, ProblemCode.MISSING_PARAMETER, p -> p.put("parameter", "id"));
      return;
    }
    Optional<Integer> limit = limit(ctx);
    if (limit.isEmpty()) {
      return;
    }
    String version = ctx.queryParam("version");
    String query = Cursor.fingerprint(id, version == null ? "*" : "=" + version);
    Long before = null;
    String cursor = ctx.queryParam("cursor");
    if (cursor != null) {
      Optional<String> position =
          Cursor.decode(cursor, Cursor.VERSIONS, query).filter(p -> POSITION.matcher(p).matches());
      if (position.isEmpty()) {
        responses.problem(ctx, ProblemCode.INVALID_CURSOR);
        return;
      }
      before = Long.parseLong(position.get());
    }
    Page<PolicyVersion, Long> page =
        store().versions(caller.organisation(), id, version, before, limit.get());
    ObjectNode body = Responses.JSON.createObjectNode();
    ArrayNode items = body.putArray("items");
    page.items().forEach(v -> items.add(PolicyJson.version(v, caller.policyAdmin())));
    Long next = page.next();
    if (next != null) {
      body.put("next", Cursor.encode(Cursor.VERSIONS, query, Long.toString(next)));
    }
    Responses.json(ctx, 200, body);
  }

  private void version(Context ctx, Caller caller) {
    Optional<String> hex = digest(ctx, ctx.pathParam("hex"), "hex");
    if (hex.isEmpty()) {
      return;
    }
    Optional<PolicyVersion> version = store().versionByDigest(caller.organisation(), hex.get());
    if (version.isEmpty()) {
      responses.problem(ctx, ProblemCode.POLICY_NOT_FOUND);
      return;
    }
    Responses.json(ctx, 200, PolicyJson.version(version.get(), caller.policyAdmin()));
  }

  private void content(Context ctx, Caller caller) {
    Optional<String> hex = digest(ctx, ctx.pathParam("hex"), "hex");
    if (hex.isEmpty()) {
      return;
    }
    Optional<StoredPolicy> stored = store().readByDigest(caller.organisation(), hex.get());
    if (stored.isEmpty()) {
      responses.problem(ctx, ProblemCode.POLICY_NOT_FOUND);
      return;
    }
    ctx.status(200).contentType(Responses.APPLICATION_JSON).result(stored.get().bytes());
  }

  private void publish(Context ctx, Caller caller) throws IOException {
    Optional<byte[]> body = policyBody(ctx);
    if (body.isEmpty()) {
      return;
    }
    AddResult result =
        store().add(caller.organisation(), body.get(), PolicyKind.PUBLISHED, caller.sub());
    switch (result) {
      case AddResult.Added added -> {
        ctx.attribute(DIGEST_ATTRIBUTE, added.version().digest());
        ctx.attribute(CHANGED_ATTRIBUTE, true);
        ctx.header("Location", "/v1/policies/sha256/" + added.version().digest());
        Responses.json(ctx, 201, PolicyJson.version(added.version(), true));
      }
      case AddResult.AlreadyStored stored -> {
        ctx.attribute(DIGEST_ATTRIBUTE, stored.version().digest());
        Responses.json(ctx, 200, PolicyJson.version(stored.version(), true));
      }
      case AddResult.VersionConflict conflict ->
          responses.problem(
              ctx,
              ProblemCode.VERSION_CONFLICT,
              p -> p.set("storedDigest", PolicyJson.digest(conflict.storedDigest())));
      case AddResult.RetiredVersion retired -> {
        ctx.attribute(DIGEST_ATTRIBUTE, retired.version().digest());
        responses.problem(ctx, ProblemCode.POLICY_VERSION_RETIRED);
      }
      case AddResult.InvalidPolicy invalid ->
          responses.problem(
              ctx,
              ProblemCode.POLICY_INVALID,
              p -> p.set("violations", PolicyJson.violations(invalid.violations())));
      case AddResult.TooLarge tooLarge -> responses.problem(ctx, ProblemCode.POLICY_TOO_LARGE);
      case AddResult.InvalidInput input -> {
        // the token check applies the store's rules, so this cannot happen
        LOG.atError()
            .setMessage("store.caller-refused")
            .addKeyValue("problem", input.problem())
            .log();
        responses.problem(ctx, ProblemCode.INTERNAL_ERROR);
      }
    }
  }

  private void retire(Context ctx, Caller caller) {
    Optional<String> hex = digest(ctx, ctx.pathParam("hex"), "hex");
    if (hex.isEmpty()) {
      return;
    }
    ctx.attribute(DIGEST_ATTRIBUTE, hex.get());
    switch (store().retireByDigest(caller.organisation(), hex.get(), caller.sub())) {
      case RetireResult.Retired retired -> {
        ctx.attribute(CHANGED_ATTRIBUTE, true);
        ObjectNode body = PolicyJson.version(retired.version(), true);
        body.put("alreadyRetired", false);
        Responses.json(ctx, 200, body);
      }
      case RetireResult.AlreadyRetired already -> {
        ObjectNode body = PolicyJson.version(already.version(), true);
        body.put("alreadyRetired", true);
        Responses.json(ctx, 200, body);
      }
      case RetireResult.NotFound notFound -> responses.problem(ctx, ProblemCode.POLICY_NOT_FOUND);
      case RetireResult.InvalidInput input -> {
        LOG.atError()
            .setMessage("store.caller-refused")
            .addKeyValue("problem", input.problem())
            .log();
        responses.problem(ctx, ProblemCode.INTERNAL_ERROR);
      }
    }
  }

  private void diffStored(Context ctx, Caller caller) {
    Optional<String> hex = digest(ctx, ctx.pathParam("hex"), "hex");
    if (hex.isEmpty()) {
      return;
    }
    String to = ctx.queryParam("to");
    if (to == null) {
      responses.problem(ctx, ProblemCode.MISSING_PARAMETER, p -> p.put("parameter", "to"));
      return;
    }
    Optional<String> toHex = digest(ctx, to, "to");
    if (toHex.isEmpty()) {
      return;
    }
    answerDiff(ctx, store().diffByDigest(caller.organisation(), hex.get(), toHex.get()));
  }

  private void diffCandidate(Context ctx, Caller caller) throws IOException {
    Optional<String> hex = digest(ctx, ctx.pathParam("hex"), "hex");
    if (hex.isEmpty()) {
      return;
    }
    Optional<byte[]> body = policyBody(ctx);
    if (body.isEmpty()) {
      return;
    }
    answerDiff(ctx, store().diffByDigest(caller.organisation(), hex.get(), body.get()));
  }

  private void answerDiff(Context ctx, DiffResult result) {
    switch (result) {
      case DiffResult.Compared compared ->
          Responses.json(ctx, 200, PolicyJson.diff(compared.diff()));
      case DiffResult.NotFound notFound -> responses.problem(ctx, ProblemCode.POLICY_NOT_FOUND);
      case DiffResult.InvalidPolicy invalid ->
          responses.problem(
              ctx,
              ProblemCode.POLICY_INVALID,
              p -> p.set("violations", PolicyJson.violations(invalid.violations())));
      case DiffResult.TooLarge tooLarge -> responses.problem(ctx, ProblemCode.POLICY_TOO_LARGE);
    }
  }

  // --- input -----------------------------------------------------------------------------------

  private Optional<Integer> limit(Context ctx) {
    String value = ctx.queryParam("limit");
    if (value == null) {
      return Optional.of(DEFAULT_LIMIT);
    }
    if (LIMIT.matcher(value).matches()) {
      int limit = Integer.parseInt(value);
      if (limit >= 1 && limit <= MAX_LIMIT) {
        return Optional.of(limit);
      }
    }
    responses.problem(ctx, ProblemCode.INVALID_LIMIT);
    return Optional.empty();
  }

  private Optional<String> digest(Context ctx, String value, String parameter) {
    if (HEX.matcher(value).matches()) {
      return Optional.of(value);
    }
    responses.problem(ctx, ProblemCode.INVALID_DIGEST, p -> p.put("parameter", parameter));
    return Optional.empty();
  }

  /**
   * Reads a policy body: {@code application/json} (parameters allowed), at most 16 MiB, with or
   * without {@code Content-Length}. Answers {@code 415} or {@code 413} itself.
   */
  private Optional<byte[]> policyBody(Context ctx) throws IOException {
    String type = ctx.header("Content-Type");
    String mediaType = type == null ? "" : type.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
    if (!mediaType.equals(Responses.APPLICATION_JSON)) {
      responses.problem(ctx, ProblemCode.UNSUPPORTED_MEDIA_TYPE);
      return Optional.empty();
    }
    if (ctx.req().getContentLengthLong() > StoreInput.MAX_POLICY_BYTES) {
      responses.problem(ctx, ProblemCode.POLICY_TOO_LARGE);
      return Optional.empty();
    }
    byte[] bytes;
    try (InputStream in = ctx.req().getInputStream()) {
      bytes = in.readNBytes(StoreInput.MAX_POLICY_BYTES + 1);
    }
    if (bytes.length > StoreInput.MAX_POLICY_BYTES) {
      responses.problem(ctx, ProblemCode.POLICY_TOO_LARGE);
      return Optional.empty();
    }
    return Optional.of(bytes);
  }
}
