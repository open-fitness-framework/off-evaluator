package org.openfitnessframework.off.evaluator.resolve;

import java.util.Objects;
import org.openfitnessframework.off.core.model.Digest;

/**
 * A supplied file that resolved no pinned artifact (AC-6).
 *
 * @param digest its SHA-256, computed by the OVA
 * @param size its size in bytes
 */
public record UnusedFile(Digest digest, long size) {
  /** Checks that nothing is missing. */
  public UnusedFile {
    Objects.requireNonNull(digest, "digest");
  }
}
