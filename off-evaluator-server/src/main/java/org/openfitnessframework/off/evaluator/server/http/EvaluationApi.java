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
import java.util.stream.Collectors;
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
import org.openfitnessframework.off.evaluator.server.gateway.Caller;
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

  /**
   * Creates the API.
   *
   * @param service the evaluation service
   * @param budget the instance's byte budget
   * @param maxBodyBytes the body limit ({@code OVA_EVALUATION_MAX_BODY_BYTES})
   */
  public EvaluationApi(EvaluationService service, ByteBudget budget, long maxBodyBytes) {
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
      Optional<EvaluationResult> watched =
          watched(() -> service.evaluate(input, lease), connection);
      if (watched.isEmpty()) {
        // EC-6: the fetches are cancelled; the bytes go back when the lease closes below
        LOG.info(
            "evaluation cancelled reason=caller-closed durationMs={}",
            (System.nanoTime() - start) / 1_000_000);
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
          log(decided, (System.nanoTime() - start) / 1_000_000);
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
  static Optional<EvaluationResult> watched(
      Callable<EvaluationResult> evaluation, CallerConnection connection)
      throws InterruptedException {
    FutureTask<EvaluationResult> task = new FutureTask<>(evaluation);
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

  private static void log(EvaluationResult.Decided decided, long millis) {
    FitnessDecision decision = decided.decision();
    DecisionResult result = decision.result();
    LOG.info(
        "evaluation evaluationStatus={} result={} errors=[{}] reports={} resolvedBytes={}"
            + " durationMs={}",
        decision.evaluationStatus().specName(),
        result == null ? "null" : result.specName(),
        decision.errors().stream()
            .map(DecisionError::code)
            .distinct()
            .collect(Collectors.joining(",")),
        decided.record().reports().size(),
        decided.resolvedBytes(),
        millis);
  }
}
