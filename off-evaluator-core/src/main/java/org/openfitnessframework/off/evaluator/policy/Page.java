package org.openfitnessframework.off.evaluator.policy;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * One page of a list read with a keyset.
 *
 * @param items the items of the page, in list order
 * @param next the key to continue after the last item; {@code null} when no item follows
 * @param <T> the item type
 * @param <K> the key type
 */
public record Page<T, K>(List<T> items, @Nullable K next) {

  /** Copies the list. */
  public Page {
    items = List.copyOf(Objects.requireNonNull(items, "items"));
  }

  /**
   * Returns the key to continue with.
   *
   * @return the key, empty on the last page
   */
  public Optional<K> nextIfAny() {
    return Optional.ofNullable(next);
  }
}
