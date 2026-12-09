package org.openfitnessframework.off.evaluator.policy;

import java.util.LinkedHashSet;
import java.util.Set;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonBoolean;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;

/**
 * Reads the OFC issuer directory's answer to {@code v1/issuers?issuer=<uri>} (PROJ-8, AC-9): a JSON
 * object whose {@code items} array holds the issuer's entry, or none. Only {@code issuer}, {@code
 * kids} and {@code kidsTruncated} are read; {@code jwksUrl} never is.
 */
final class DraftDirectory {

  private DraftDirectory() {}

  /** The outcome of reading an answer. */
  sealed interface Reading {}

  /** Not the directory's JSON. */
  record NotDirectory() implements Reading {}

  /** The directory does not list the issuer. */
  record NotListed() implements Reading {}

  /**
   * The issuer's entry.
   *
   * @param kids the {@code kid}s the OFC has seen in its reports
   * @param kidsTruncated whether the issuer has used more keys than listed
   */
  record Listed(Set<String> kids, boolean kidsTruncated) implements Reading {
    Listed {
      kids = Set.copyOf(kids);
    }
  }

  static Reading read(byte[] body, String issuer) {
    Validation<JsonValue> parsed = OffJson.parse(body);
    if (!parsed.isValid()
        || !(parsed.value() instanceof JsonObject answer)
        || !(answer.get("items").orElse(null) instanceof JsonArray items)) {
      return new NotDirectory();
    }
    for (JsonValue item : items.elements()) {
      if (!(item instanceof JsonObject entry)) {
        return new NotDirectory();
      }
      if (!new JsonString(issuer).equals(entry.get("issuer").orElse(null))) {
        continue;
      }
      if (!(entry.get("kids").orElse(null) instanceof JsonArray kids)
          || !(entry.get("kidsTruncated").orElse(null) instanceof JsonBoolean truncated)) {
        return new NotDirectory();
      }
      Set<String> seen = new LinkedHashSet<>();
      for (JsonValue kid : kids.elements()) {
        if (!(kid instanceof JsonObject k)
            || !(k.get("kid").orElse(null) instanceof JsonString s)) {
          return new NotDirectory();
        }
        seen.add(s.value());
      }
      return new Listed(seen, truncated.value());
    }
    return new NotListed();
  }
}
