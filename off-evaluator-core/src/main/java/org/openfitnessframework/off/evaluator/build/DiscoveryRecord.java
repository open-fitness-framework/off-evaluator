package org.openfitnessframework.off.evaluator.build;

import java.time.Instant;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * {@code record.discovery} of a built decision (AC-24).
 *
 * @param purpose the purpose the profile was found by; {@code null} when the build pinned it
 * @param assetId the asset searched
 * @param searchedAt when the first report page was asked, whole seconds
 * @param pages report pages read
 * @param listed reports listed
 * @param pinned reports pinned
 * @param notYetValid listed reports left out because their {@code validFrom} is after {@code
 *     evaluatedAt}
 * @param withdrawnPinned pinned reports the OFC lists as withdrawn
 * @param stopped whether the search stopped after more than 10,000 reports
 */
public record DiscoveryRecord(
    @Nullable String purpose,
    String assetId,
    Instant searchedAt,
    int pages,
    int listed,
    int pinned,
    int notYetValid,
    int withdrawnPinned,
    boolean stopped) {
  /** Checks that nothing is missing. */
  public DiscoveryRecord {
    Objects.requireNonNull(assetId, "assetId");
    Objects.requireNonNull(searchedAt, "searchedAt");
  }
}
