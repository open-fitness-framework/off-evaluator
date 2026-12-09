package org.openfitnessframework.off.evaluator.policy;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.json.JsonValue;

/**
 * A value shown in a diff entry.
 *
 * @param value the effective value; {@code null} only for {@link ValueSource#NOT_SET}
 * @param source where it comes from
 */
public record DiffValue(@Nullable JsonValue value, ValueSource source) {

  /** Checks that a value is present unless it is not set. */
  public DiffValue {
    Objects.requireNonNull(source, "source");
    if ((value == null) != (source == ValueSource.NOT_SET)) {
      throw new IllegalArgumentException("a value is missing exactly when it is not set");
    }
  }

  static DiffValue stated(JsonValue value) {
    return new DiffValue(value, ValueSource.STATED);
  }

  static DiffValue specificationDefault(JsonValue value) {
    return new DiffValue(value, ValueSource.SPECIFICATION_DEFAULT);
  }

  static DiffValue notSet() {
    return new DiffValue(null, ValueSource.NOT_SET);
  }
}
