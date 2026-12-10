package org.openfitnessframework.off.evaluator.evaluate;

import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import org.openfitnessframework.off.core.model.Digest;

/** Where the {@code id} of a decision comes from. */
@FunctionalInterface
public interface DecisionIds {

  /** Prefix of a decision id derived from the request digest. */
  String REQUEST_DIGEST_PREFIX = "urn:ova:decision:";

  /**
   * The id of the next decision.
   *
   * @param request the SHA-256 digest of the request bytes
   * @return an absolute URI
   */
  String next(Digest request);

  /**
   * A fresh {@code urn:uuid:} per decision (PROJ-7, AC-21).
   *
   * @param uuids random UUIDs (version 4)
   * @return the ids
   */
  static DecisionIds random(Supplier<UUID> uuids) {
    Objects.requireNonNull(uuids, "uuids");
    return request -> "urn:uuid:" + uuids.get().toString().toLowerCase(Locale.ROOT);
  }

  /**
   * {@code urn:ova:decision:} followed by the request's SHA-256 in lower-case hex, so the same
   * request always gets the same id (PROJ-9, AC-19).
   *
   * @return the ids
   */
  static DecisionIds fromRequestDigest() {
    // off-core's digest values are lower-case hex already
    return request -> REQUEST_DIGEST_PREFIX + request.value();
  }
}
