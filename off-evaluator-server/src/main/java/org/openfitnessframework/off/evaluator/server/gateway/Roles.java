package org.openfitnessframework.off.evaluator.server.gateway;

import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;

/**
 * Reads roles from the role claim (AC-5): an array with an element equal to the role, or a string
 * whose space-separated values include it. Exact match; empty values are ignored; a missing claim
 * or one of another type holds no role.
 */
final class Roles {

  private Roles() {}

  static boolean holds(@Nullable JsonValue claim, String role) {
    if (claim instanceof JsonArray array) {
      return array.elements().stream()
          .anyMatch(e -> e instanceof JsonString s && s.value().equals(role));
    }
    if (claim instanceof JsonString s) {
      for (String value : s.value().split(" ", -1)) {
        if (!value.isEmpty() && value.equals(role)) {
          return true;
        }
      }
    }
    return false;
  }
}
