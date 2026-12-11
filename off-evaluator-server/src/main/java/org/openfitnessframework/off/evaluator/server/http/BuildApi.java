package org.openfitnessframework.off.evaluator.server.http;

import io.javalin.http.Context;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.value.Timestamps;
import org.openfitnessframework.off.evaluator.build.BuildBody;
import org.openfitnessframework.off.evaluator.build.BuildBodyReader;
import org.openfitnessframework.off.evaluator.build.BuildOutcome;
import org.openfitnessframework.off.evaluator.build.RequestBuilder;
import org.openfitnessframework.off.evaluator.evaluate.ByteBudget;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationCapacityException;
import org.openfitnessframework.off.evaluator.observe.LogContext;
import org.openfitnessframework.off.evaluator.server.gateway.Caller;
import org.openfitnessframework.off.evaluator.server.metrics.OvaMetrics;
import tools.jackson.databind.node.ArrayNode;

/**
 * The work of {@code POST /v1/evaluations:build} after sign-in (PROJ-11): the body (AC-2 to AC-4),
 * the build through OFC discovery, and the answer with {@code decision}, {@code request} and {@code
 * record} with {@code discovery}, or a problem. The OVA keeps no request or decision.
 */
public final class BuildApi {

  /** Most bytes of a build body (AC-2). */
  public static final long MAX_BODY_BYTES = 1024 * 1024;

  /** Seconds in {@code Retry-After} when the OFC could not be searched (AC-18). */
  static final String RETRY_AFTER_OFC = "10";

  /** The {@code kind} of an evaluation of a built request (AC-33). */
  static final String KIND_BUILT = "built";

  /** The detail of {@code POLICY_NOT_FOUND} in a build (AC-7, AC-8). */
  static final String POLICY_NOT_FOUND_DETAIL =
      "Your organisation has no trust policy version that matches: by id alone, no version that is"
          + " not retired; by id and digest, no such version. Check the id and digest, or list"
          + " your organisation's policies and their versions.";

  private final RequestBuilder builder;
  private final ByteBudget budget;
  private final Clock clock;
  private final Supplier<UUID> uuids;
  private final @Nullable OvaMetrics metrics;

  /**
   * Creates the API.
   *
   * @param builder the request builder
   * @param budget the instance's byte budget, shared with {@code POST /v1/evaluations}
   * @param clock for the default {@code evaluatedAt}
   * @param uuids for the default request {@code id}
   * @param metrics the metrics, {@code null} for none
   */
  public BuildApi(
      RequestBuilder builder,
      ByteBudget budget,
      Clock clock,
      Supplier<UUID> uuids,
      @Nullable OvaMetrics metrics) {
    this.builder = Objects.requireNonNull(builder, "builder");
    this.budget = Objects.requireNonNull(budget, "budget");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.uuids = Objects.requireNonNull(uuids, "uuids");
    this.metrics = metrics;
  }

  /** Builds and evaluates for a caller with the role {@code ova:evaluate}. */
  void build(Context ctx, Caller caller, Responses responses) throws InterruptedException {
    long start = System.nanoTime();
    String contentType = ctx.header("Content-Type");
    if (!isJson(contentType)) {
      responses.problem(ctx, ProblemCode.UNSUPPORTED_MEDIA_TYPE);
      return;
    }
    List<String> decidedAtValues = ctx.queryParams("decidedAt");
    Instant decidedAt = null;
    if (!decidedAtValues.isEmpty()) {
      Validation<Instant> parsed =
          decidedAtValues.size() == 1 ? Timestamps.parse(decidedAtValues.getFirst(), "") : null;
      if (parsed == null || !parsed.isValid()) {
        responses.problem(ctx, ProblemCode.INVALID_DECIDED_AT);
        return;
      }
      decidedAt = parsed.value();
    }
    if (ctx.req().getContentLengthLong() > MAX_BODY_BYTES) {
      // before the input stream is asked for, so that no 100 Continue invites the body
      responses.problem(ctx, ProblemCode.REQUEST_TOO_LARGE);
      return;
    }
    try (ByteBudget.Lease lease = budget.open()) {
      byte[] bytes;
      try {
        bytes =
            EvaluationBody.read(
                    ctx.req().getInputStream(),
                    ctx.req().getContentLengthLong(),
                    Objects.requireNonNull(contentType),
                    EvaluationBody.Kind.JSON,
                    MAX_BODY_BYTES,
                    lease)
                .request();
      } catch (EvaluationBody.Refused refused) {
        responses.problem(ctx, refused.code());
        return;
      } catch (IOException e) {
        responses.problem(ctx, ProblemCode.INVALID_BODY);
        return;
      }
      BuildBody body;
      switch (BuildBodyReader.read(bytes, true, clock, uuids)) {
        case BuildBodyReader.Read.NotAnObject n -> {
          responses.problem(ctx, ProblemCode.INVALID_BODY);
          return;
        }
        case BuildBodyReader.Read.Invalid invalid -> {
          responses.problem(
              ctx,
              ProblemCode.BUILD_INVALID,
              p -> p.set("violations", BuildJson.violations(invalid.violations())));
          return;
        }
        case BuildBodyReader.Read.Valid valid -> body = valid.body();
      }
      // the body is not needed any more
      lease.give(bytes.length);
      String requestId = RequestObservation.requestId(ctx);
      CallerConnection connection = CallerConnection.of(ctx.req());
      Instant given = decidedAt;
      Optional<BuildOutcome> watched =
          EvaluationApi.watched(
              LogContext.with(
                  requestId,
                  () -> builder.build(body, caller.organisation(), given, lease, requestId)),
              connection);
      if (watched.isEmpty()) {
        EvaluationApi.cancelled(start);
        return;
      }
      if (connection.sentMore()) {
        ctx.header("Connection", "close");
      }
      answer(ctx, responses, watched.get(), start);
    } catch (EvaluationCapacityException e) {
      ctx.header("Retry-After", EvaluationApi.RETRY_AFTER_CAPACITY);
      responses.problem(ctx, ProblemCode.EVALUATION_CAPACITY);
    }
  }

  private void answer(Context ctx, Responses responses, BuildOutcome outcome, long start) {
    switch (outcome) {
      case BuildOutcome.Decided decided -> {
        byte[] answer = EvaluationJson.answer(decided.decided(), decided.discovery());
        ctx.status(200).contentType(Responses.APPLICATION_JSON).result(answer);
        EvaluationApi.decided(decided.decided(), KIND_BUILT, System.nanoTime() - start, metrics);
      }
      case BuildOutcome.Invalid invalid ->
          responses.problem(
              ctx,
              ProblemCode.BUILD_INVALID,
              p -> p.set("violations", BuildJson.violations(invalid.violations())));
      case BuildOutcome.EvaluatedAtInFuture f ->
          responses.problem(ctx, ProblemCode.EVALUATED_AT_IN_FUTURE);
      case BuildOutcome.DecidedAtBeforeEvaluatedAt b ->
          responses.problem(ctx, ProblemCode.DECIDED_AT_BEFORE_EVALUATED_AT);
      case BuildOutcome.OfcNotConfigured n ->
          responses.problem(ctx, ProblemCode.OFC_NOT_CONFIGURED);
      case BuildOutcome.OfcUnavailable u -> {
        ctx.header("Retry-After", RETRY_AFTER_OFC);
        responses.problem(ctx, ProblemCode.OFC_UNAVAILABLE);
      }
      case BuildOutcome.PolicyNotFound n ->
          responses.problem(
              ctx, ProblemCode.POLICY_NOT_FOUND, 422, POLICY_NOT_FOUND_DETAIL, p -> {});
      case BuildOutcome.PolicyRetired r -> responses.problem(ctx, ProblemCode.POLICY_RETIRED);
      case BuildOutcome.ProfileNotFound notFound -> {
        String detail =
            responses.entry(ProblemCode.PROFILE_NOT_FOUND).detail()
                + BuildJson.sourcesText(notFound.asked());
        ArrayNode sources = BuildJson.sources(notFound.asked());
        responses.problem(
            ctx,
            ProblemCode.PROFILE_NOT_FOUND,
            responses.entry(ProblemCode.PROFILE_NOT_FOUND).status(),
            detail,
            p -> p.set("sources", sources));
      }
      case BuildOutcome.ProfileAmbiguous ambiguous ->
          responses.problem(
              ctx,
              ProblemCode.PROFILE_AMBIGUOUS,
              p -> p.set("versions", BuildJson.versions(ambiguous.versions())));
    }
  }

  private static boolean isJson(@Nullable String contentType) {
    return contentType != null
        && contentType.split(";", 2)[0].strip().toLowerCase(Locale.ROOT).equals("application/json");
  }
}
