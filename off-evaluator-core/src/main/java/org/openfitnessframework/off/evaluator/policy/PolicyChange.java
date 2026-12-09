package org.openfitnessframework.off.evaluator.policy;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * One change between two policies.
 *
 * @param location where, e.g. {@code
 *     trustedIssuers["https://a.example"].keys["https://a.example#k1"]}
 * @param kind what happened
 * @param oldValue the old value, {@code null} for {@link ChangeKind#ADDED}
 * @param newValue the new value, {@code null} for {@link ChangeKind#REMOVED}
 */
public record PolicyChange(
    String location, ChangeKind kind, @Nullable DiffValue oldValue, @Nullable DiffValue newValue) {

  /** Checks that the values fit the kind. */
  public PolicyChange {
    Objects.requireNonNull(location, "location");
    Objects.requireNonNull(kind, "kind");
    if ((oldValue == null) != (kind == ChangeKind.ADDED)
        || (newValue == null) != (kind == ChangeKind.REMOVED)) {
      throw new IllegalArgumentException("values do not fit " + kind);
    }
  }
}
