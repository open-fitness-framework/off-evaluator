package org.openfitnessframework.off.evaluator.server.http;

import io.javalin.http.Context;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.model.DecisionError;
import org.openfitnessframework.off.core.model.DecisionResult;
import org.openfitnessframework.off.core.model.FitnessDecision;
import org.openfitnessframework.off.core.value.Timestamps;
import org.openfitnessframework.off.evaluator.definition.SupportedSet;
import org.openfitnessframework.off.evaluator.evaluate.ByteBudget;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationCapacityException;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationInput;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationResult;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationService;
import org.openfitnessframework.off.evaluator.observe.LogContext;
import org.openfitnessframework.off.evaluator.server.gateway.Caller;
import org.openfitnessframework.off.evaluator.server.metrics.OvaMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@code GET /v1/definitions/supported} (public) and the work of {@code POST /v1/evaluations} after
 * sign-in (PROJ-7). The OVA keeps no decision, request or record.
 */
public final class EvaluationApi {

  /** {@code Cache-Control} of the listing (AC-10). */
  static final String LISTING_CACHE = "public, max-age=300";

  /** Seconds in {@code Retry-After} when the byte budget has no room (AC-40). */
  static final String RETRY_AFTER_CAPACITY = "5";

  /** How often the caller's connection is checked while an evaluation runs (EC-6). */
  static final long WATCH_MILLIS = 100;

  private static final Logger LOG = LoggerFactory.getLogger(EvaluationApi.class);

  private final EvaluationService service;
  private final ByteBudget budget;
  private final long maxBodyBytes;
  private final @Nullable OvaMetrics metrics;

  /**
   * Creates the API.
   *
   * @param service the evaluation service
   * @param budget the instance's byte budget
   * @param maxBodyBytes the body limit ({@code OVA_EVALUATION_MAX_BODY_BYTES})
   */
  public EvaluationApi(EvaluationService service, ByteBudget budget, long maxBodyBytes) {
    this(service, budget, maxBodyBytes, null);
  }

  /**
   * Creates the API that counts decisions in the metrics (PROJ-13).
   *
   * @param service the evaluation service
   * @param budget the instance's byte budget
   * @param maxBodyBytes the body limit ({@code OVA_EVALUATION_MAX_BODY_BYTES})
   * @param metrics the metrics, {@code null} for none
   */
  public EvaluationApi(
      EvaluationService service,
      ByteBudget budget,
      long maxBodyBytes,
      @Nullable OvaMetrics metrics) {
    this.metrics = metrics;
    this.service = Objects.requireNonNull(service, "service");
    this.budget = Objects.requireNonNull(budget, "budget");
    this.maxBodyBytes = maxBodyBytes;
  }

  SupportedSet definitions() {
    return service.definitions();
  }

  static void listing(Context ctx, SupportedSet definitions) {
    ctx.header("Cache-Control", LISTING_CACHE);
    Responses.json(ctx, 200, EvaluationJson.supported(definitions));
  }

  /** Evaluates the body for a caller with the role {@code ova:evaluate}. */
  void evaluate(Context ctx, Caller caller, Responses responses) throws InterruptedException {
    long start = System.nanoTime();
    String contentType = ctx.header("Content-Type");
    Optional<EvaluationBody.Kind> kind = EvaluationBody.kind(contentType);
    if (kind.isEmpty()) {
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
    try (ByteBudget.Lease lease = budget.open()) {
      EvaluationBody.Parts parts;
      try {
        parts =
            EvaluationBody.read(
                ctx.req().getInputStream(),
                ctx.req().getContentLengthLong(),
                Objects.requireNonNull(contentType),
                kind.get(),
                maxBodyBytes,
                lease);
      } catch (EvaluationBody.Refused refused) {
        responses.problem(ctx, refused.code());
        return;
      } catch (IOException e) {
        // the caller closed the connection or sent a broken body: nothing to evaluate
        responses.problem(ctx, ProblemCode.INVALID_BODY);
        return;
      }
      EvaluationInput input =
          new EvaluationInput(parts.request(), parts.files(), caller.organisation(), decidedAt);
      CallerConnection connection = CallerConnection.of(ctx.req());
      String requestId = RequestObservation.requestId(ctx);
      Optional<EvaluationResult> watched =
          watched(
              LogContext.with(requestId, () -> service.evaluate(input, lease, requestId)),
              connection);
      if (watched.isEmpty()) {
        // EC-6: the fetches are cancelled; the bytes go back when the lease closes below
        cancelled(start);
        return;
      }
      if (connection.sentMore()) {
        // bytes after the body were consumed by the watch; the caller must not reuse the connection
        ctx.header("Connection", "close");
      }
      EvaluationResult result = watched.get();
      switch (result) {
        case EvaluationResult.EvaluatedAtInFuture future ->
            responses.problem(ctx, ProblemCode.EVALUATED_AT_IN_FUTURE);
        case EvaluationResult.DecidedAtBeforeEvaluatedAt before ->
            responses.problem(ctx, ProblemCode.DECIDED_AT_BEFORE_EVALUATED_AT);
        case EvaluationResult.Decided decided -> {
          byte[] answer = EvaluationJson.answer(decided);
          ctx.status(200).contentType(Responses.APPLICATION_JSON).result(answer);
          decided(decided, KIND_SUPPLIED, TRUST_CURATED, System.nanoTime() - start, metrics);
        }
      }
    } catch (EvaluationCapacityException e) {
      ctx.header("Retry-After", RETRY_AFTER_CAPACITY);
      responses.problem(ctx, ProblemCode.EVALUATION_CAPACITY);
    }
  }

  /**
   * Runs the evaluation on a thread of its own and watches the caller's connection meanwhile
   * (EC-6). If the caller closes it, the evaluation is interrupted, which cancels its fetches and
   * waits in the byte budget, and the method returns once the evaluation's thread has ended.
   *
   * @return the result, empty if the caller has gone
   */
  static <T> Optional<T> watched(Callable<T> evaluation, CallerConnection connection)
      throws InterruptedException {
    FutureTask<T> task = new FutureTask<>(evaluation);
    Thread thread = Thread.ofVirtual().name("ova-evaluation").start(task);
    try {
      while (true) {
        try {
          return Optional.of(task.get(WATCH_MILLIS, TimeUnit.MILLISECONDS));
        } catch (TimeoutException e) {
          if (connection.closed()) {
            thread.interrupt();
            thread.join();
            return Optional.empty();
          }
        } catch (ExecutionException e) {
          Throwable cause = e.getCause();
          if (cause instanceof RuntimeException runtime) {
            throw runtime;
          }
          if (cause instanceof Error error) {
            throw error;
          }
          throw new IllegalStateException("the evaluation failed", cause);
        }
      }
    } catch (InterruptedException e) {
      thread.interrupt();
      throw e;
    }
  }

  /** The event of an evaluation the caller left (EC-6). */
  static void cancelled(long start) {
    LOG.atInfo()
        .setMessage("evaluation.cancelled")
        .addKeyValue("reason", "caller-closed")
        .addKeyValue("durationMs", (System.nanoTime() - start) / 1_000_000)
        .log();
  }

  /** The event of a decision (AC-11) and its metrics; {@code kind} supplied or built. */
  static void decided(
      EvaluationResult.Decided decided,
      String kind,
      String trust,
      long nanos,
      @Nullable OvaMetrics metrics) {
    FitnessDecision decision = decided.decision();
    DecisionResult result = decision.result();
    List<String> errors = decision.errors().stream().map(DecisionError::code).distinct().toList();
    String status = decision.evaluationStatus().specName();
    String resultName = result == null ? null : result.specName();
    LOG.atInfo()
        .setMessage("evaluation.decided")
        .addKeyValue("id", decision.id())
        .addKeyValue("kind", kind)
        .addKeyValue("evaluationStatus", status)
        .addKeyValue("result", resultName)
        .addKeyValue("errors", errors)
        .addKeyValue("reports", decided.record().reports().size())
        .addKeyValue("resolvedBytes", decided.resolvedBytes())
        .addKeyValue("durationMs", nanos / 1_000_000)
        .log();
    OvaMetrics m = metrics;
    if (m != null) {
      m.decision(kind, trust, status, resultName, errors, decided.resolvedBytes(), nanos);
    }
  }

  /** The {@code kind} of an evaluation of a supplied request. */
  static final String KIND_SUPPLIED = "supplied";

  /** The {@code trust} label of an evaluation with a curated policy (PROJ-12, AC-22). */
  static final String TRUST_CURATED = "curated";

  /** The {@code trust} label of an open-trust build (PROJ-12, AC-22). */
  static final String TRUST_OPEN = "open";
}
