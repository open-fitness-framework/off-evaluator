package org.openfitnessframework.off.evaluator.build;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.Digest;

/**
 * The trust policy a build names (AC-7, AC-8).
 *
 * @param id the policy {@code id}
 * @param digest the digest of one version; {@code null} for the newest version not retired
 */
public record PolicyName(String id, @Nullable Digest digest) {
  /** Checks that nothing is missing. */
  public PolicyName {
    Objects.requireNonNull(id, "id");
  }
}
