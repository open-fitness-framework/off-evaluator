package org.openfitnessframework.off.evaluator.evaluate;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.Evaluator;
import org.openfitnessframework.off.evaluator.definition.SupportedSet;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;
import org.openfitnessframework.off.evaluator.fetch.HostResolver;
import org.openfitnessframework.off.evaluator.resolve.Resolver;
import org.openfitnessframework.off.evaluator.resolve.ResolverSettings;

/**
 * PROJ-7's evaluation from files only (PROJ-9): the resolver knows supplied files and the policy
 * files and no network source, so no fetcher is created and nothing is fetched; no database is
 * used. For {@code ova evaluate} and the conformance adapter.
 */
public final class OfflineEvaluation {

  /** The organisation of every offline evaluation; policy files authorize for any. */
  public static final String ORGANISATION = "offline";

  private OfflineEvaluation() {}

  /**
   * Creates an evaluation service without network sources.
   *
   * @param policies the authorized policies and their bytes
   * @param definitions the supported definitions
   * @param identity {@code evaluator} of every decision
   * @param maxTotalBytes the total of resolved artifacts per evaluation
   * @param clock the clock for {@code decidedAt} (when not given) and the resolution deadline
   * @param ids the decision ids
   * @return the service
   */
  public static EvaluationService service(
      PolicyFiles policies,
      SupportedSet definitions,
      Evaluator identity,
      long maxTotalBytes,
      Clock clock,
      DecisionIds ids) {
    Resolver resolver =
        new Resolver(
            ResolverSettings.offline(),
            FetchRules.defaults(),
            HostResolver.NONE,
            policies,
            clock,
            maxTotalBytes);
    return new EvaluationService(resolver, policies, definitions, identity, clock, ids);
  }

  /**
   * One offline evaluation call.
   *
   * @param request the request bytes exactly as read
   * @param files the supplied files exactly as read
   * @param decidedAt the given {@code decidedAt}; {@code null} to take it from the clock
   * @return the input
   */
  public static EvaluationInput input(
      byte[] request, List<byte[]> files, @Nullable Instant decidedAt) {
    return new EvaluationInput(request, files, ORGANISATION, decidedAt);
  }

  /**
   * One offline evaluation call with the request pinned under a given {@code id}.
   *
   * @param request the request bytes exactly as read
   * @param files the supplied files exactly as read
   * @param decidedAt the given {@code decidedAt}
   * @param requestId the {@code id} of the request in the decision, an absolute URI
   * @return the input
   */
  public static EvaluationInput input(
      byte[] request, List<byte[]> files, Instant decidedAt, String requestId) {
    return new EvaluationInput(request, files, ORGANISATION, decidedAt, requestId);
  }
}
