package org.openfitnessframework.off.evaluator.e2e;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/**
 * Compares a decision of the OVA with an expected decision of the specification's examples
 * (PROJ-14, AC-10, AC-11, AC-13, AC-16, AC-17): every JSON Pointer at which they differ, except the
 * differences the spec allows. Objects are compared by member name, arrays by position (off-core
 * sorts trace entries, so the order of reports does not matter), numbers by value.
 */
final class DecisionComparison {

  /** PROJ-11's discovery line (AC-21), before the asset id. */
  static final String DISCOVERY_START =
      "Evidence set discovered by the evaluator: every report the deployment's OFF Catalogue"
          + " listed for assetId ";

  /** PROJ-11's discovery line, after {@code searchedAt}. */
  static final String DISCOVERY_END =
      ", withdrawn reports included, with validFrom at or before evaluatedAt; no other source was"
          + " searched.";

  /** How {@code limitations} of a supplied request is compared (AC-11). */
  enum Limitations {
    /** Appendix A: equal. */
    EQUAL,
    /** A guide: the same number of lines and every line after the first equal. */
    AFTER_FIRST
  }

  private DecisionComparison() {}

  /**
   * A decision for a supplied request (AC-10, AC-11): every member but {@code id}, {@code
   * evaluator}, {@code limitations} and {@code request.id} equal; {@code request.id} is the posted
   * request's own {@code id}; {@code limitations} by its rule.
   *
   * @param expected the expected decision
   * @param actual the OVA's decision
   * @param requestId the posted request's own {@code id}
   * @param rule the rule for {@code limitations}
   * @return the pointers of all differences, sorted; empty if the decision reproduces the example
   */
  static List<String> supplied(
      JsonNode expected, JsonNode actual, String requestId, Limitations rule) {
    Set<String> found = new TreeSet<>();
    walk("", expected, actual, Set.of("/id", "/evaluator", "/limitations", "/request/id"), found);
    if (!actual.path("request").path("id").isString()
        || !actual.path("request").path("id").asString().equals(requestId)) {
      found.add("/request/id");
    }
    switch (rule) {
      case EQUAL ->
          walk(
              "/limitations",
              expected.get("limitations"),
              actual.get("limitations"),
              Set.of(),
              found);
      case AFTER_FIRST -> afterFirst(expected, actual, found);
    }
    return List.copyOf(found);
  }

  /**
   * A decision for a built request (AC-13): every member but {@code id}, {@code evaluator}, {@code
   * request} and {@code limitations} equal; the first line of {@code limitations} is the discovery
   * line for the asset, the others as for a guide.
   *
   * @param expected the expected decision
   * @param actual the OVA's decision
   * @param assetId the asset the build searched
   * @return the pointers of all differences, sorted; empty if the decision reproduces the example
   */
  static List<String> built(JsonNode expected, JsonNode actual, String assetId) {
    Set<String> found = new TreeSet<>();
    walk("", expected, actual, Set.of("/id", "/evaluator", "/request", "/limitations"), found);
    afterFirst(expected, actual, found);
    JsonNode first = actual.path("limitations").path(0);
    if (!first.isString()
        || !first.asString().startsWith(DISCOVERY_START + assetId + " at ")
        || !first.asString().endsWith(DISCOVERY_END)) {
      found.add("/limitations/0");
    }
    return List.copyOf(found);
  }

  /**
   * Every pointer at which two JSON values differ.
   *
   * @param expected the expected value
   * @param actual the actual value
   * @return the pointers, sorted; empty if equal
   */
  static List<String> differences(JsonNode expected, JsonNode actual) {
    Set<String> found = new TreeSet<>();
    walk("", expected, actual, Set.of(), found);
    return List.copyOf(found);
  }

  /** AC-11 for a guide: the same number of lines, every line after the first equal. */
  private static void afterFirst(JsonNode expected, JsonNode actual, Set<String> found) {
    JsonNode e = expected.get("limitations");
    JsonNode a = actual.get("limitations");
    if (e == null || a == null || !e.isArray() || !a.isArray()) {
      if (e != null || a != null) {
        found.add("/limitations");
      }
      return;
    }
    int common = Math.min(e.size(), a.size());
    for (int i = 1; i < common; i++) {
      walk("/limitations/" + i, e.get(i), a.get(i), Set.of(), found);
    }
    for (int i = common; i < Math.max(e.size(), a.size()); i++) {
      found.add("/limitations/" + i);
    }
  }

  private static void walk(
      String pointer,
      @Nullable JsonNode expected,
      @Nullable JsonNode actual,
      Set<String> skip,
      Set<String> found) {
    if (skip.contains(pointer)) {
      return;
    }
    if (expected == null || actual == null) {
      if (expected != null || actual != null) {
        found.add(pointer);
      }
      return;
    }
    if (expected.isObject() && actual.isObject()) {
      Set<String> names = new TreeSet<>(expected.propertyNames());
      names.addAll(actual.propertyNames());
      for (String name : names) {
        String child = pointer + "/" + escape(name);
        JsonNode e = expected.get(name);
        JsonNode a = actual.get(name);
        if (skip.contains(child)) {
          continue;
        }
        if (e == null || a == null) {
          found.add(child);
        } else {
          walk(child, e, a, skip, found);
        }
      }
      return;
    }
    if (expected.isArray() && actual.isArray()) {
      int common = Math.min(expected.size(), actual.size());
      for (int i = 0; i < common; i++) {
        walk(pointer + "/" + i, expected.get(i), actual.get(i), skip, found);
      }
      for (int i = common; i < Math.max(expected.size(), actual.size()); i++) {
        found.add(pointer + "/" + i);
      }
      return;
    }
    if (expected.isNumber() && actual.isNumber()) {
      if (expected.decimalValue().compareTo(actual.decimalValue()) != 0) {
        found.add(pointer);
      }
      return;
    }
    if (!expected.equals(actual)) {
      found.add(pointer);
    }
  }

  private static String escape(String name) {
    return name.replace("~", "~0").replace("/", "~1");
  }

  /**
   * The pointers as one line for the summary.
   *
   * @param pointers the differences
   * @return comma-separated pointers in code spans
   */
  static String describe(List<String> pointers) {
    List<String> parts = new ArrayList<>();
    for (String pointer : pointers) {
      parts.add("`" + (pointer.isEmpty() ? "/" : pointer) + "`");
    }
    return String.join(", ", parts);
  }
}
