package org.openfitnessframework.off.evaluator.policy;

import java.util.Arrays;
import java.util.Objects;

/**
 * A stored version with its exact bytes.
 *
 * @param version the version
 * @param bytes the bytes exactly as added; a copy is returned
 */
// bytes are copied in and out, and equals/hashCode compare the content
@SuppressWarnings("ArrayRecordComponent")
public record StoredPolicy(PolicyVersion version, byte[] bytes) {

  /** Copies the bytes. */
  public StoredPolicy {
    Objects.requireNonNull(version, "version");
    bytes = Objects.requireNonNull(bytes, "bytes").clone();
  }

  @Override
  public byte[] bytes() {
    return bytes.clone();
  }

  @Override
  public boolean equals(Object o) {
    return o instanceof StoredPolicy other
        && version.equals(other.version)
        && Arrays.equals(bytes, other.bytes);
  }

  @Override
  public int hashCode() {
    return 31 * version.hashCode() + Arrays.hashCode(bytes);
  }

  @Override
  public String toString() {
    // never the content
    return "StoredPolicy[version=" + version + ", bytes=" + bytes.length + " bytes]";
  }
}
