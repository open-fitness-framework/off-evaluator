package org.openfitnessframework.off.evaluator.server.health;

import java.time.Duration;
import java.util.Locale;
import java.util.Objects;
import org.openfitnessframework.off.evaluator.fetch.FetchLimits;
import org.openfitnessframework.off.evaluator.fetch.FetchLocation;
import org.openfitnessframework.off.evaluator.fetch.FetchResult;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;
import org.openfitnessframework.off.evaluator.fetch.Fetcher;
import org.openfitnessframework.off.evaluator.fetch.HostResolver;

/**
 * {@code ofc} (AC-8): only with an OFC, never critical. Up while {@code GET
 * <OVA_OFC_BASE_URL>readyz} answers exactly 200 within the limit, fetched through the Section 13
 * fetcher with the fetch settings of PROJ-6 (allowlist, extra CA certificates, {@code
 * OVA_FETCH_TIMEOUT}) and no redirects.
 */
public final class OfcComponent implements HealthComponent {

  /** The component's name. */
  public static final String NAME = "ofc";

  /** Most bytes read from the answer; its content is not used. */
  static final int MAX_BYTES = 64 * 1024;

  private final Fetcher fetcher;
  private final FetchLocation readyz;

  /**
   * Creates the component.
   *
   * @param ofc the OFC base ({@code OVA_OFC_BASE_URL})
   * @param rules the fetch rules
   * @param resolver resolves host names
   * @param fetchTimeout {@code OVA_FETCH_TIMEOUT}; the check uses at most {@link
   *     HealthChecks#CHECK_LIMIT}
   */
  public OfcComponent(
      FetchLocation ofc, FetchRules rules, HostResolver resolver, Duration fetchTimeout) {
    Duration timeout =
        fetchTimeout.compareTo(HealthChecks.CHECK_LIMIT) < 0
            ? fetchTimeout
            : HealthChecks.CHECK_LIMIT;
    this.fetcher = new Fetcher(rules, resolver, new FetchLimits(MAX_BYTES, timeout, timeout, 0));
    this.readyz = Objects.requireNonNull(ofc, "ofc").readyz();
  }

  @Override
  public String name() {
    return NAME;
  }

  @Override
  public boolean critical() {
    return false;
  }

  @Override
  public Outcome check() {
    return switch (fetcher.get(readyz, "application/json, */*")) {
      case FetchResult.Fetched fetched ->
          fetched.status() == 200 ? Outcome.UP : Outcome.down("status " + fetched.status());
      case FetchResult.Failed failed ->
          switch (failed.failure()) {
            case TIMEOUT -> Outcome.down(Outcome.TIMEOUT);
            case HTTP_STATUS, REDIRECT -> Outcome.down("status " + failed.status());
            default ->
                Outcome.down(failed.failure().name().toLowerCase(Locale.ROOT).replace('_', ' '));
          };
    };
  }
}
