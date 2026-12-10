package org.openfitnessframework.off.evaluator.server.cli;

import tools.jackson.databind.JsonNode;

/**
 * The texts of the {@code ova policy} commands for people (PROJ-15): plain text, made from the same
 * JSON the API and {@code --json} use, so both forms say the same. Holds codes, pointers, ids and
 * digests; values of a diff are shown as compact JSON.
 */
final class PolicyTexts {

  static final String INDENT = "  ";

  private PolicyTexts() {}

  /** {@code sha-256 <hex>} of a digest object. */
  static String digest(JsonNode digest) {
    return digest.path("algorithm").asString() + " " + digest.path("value").asString();
  }

  /** One line per violation: pointer, code and, for syntax errors, the position in the bytes. */
  static String violations(JsonNode violations, String indent) {
    StringBuilder out = new StringBuilder();
    for (JsonNode violation : violations) {
      String pointer = violation.path("pointer").asString();
      out.append(indent)
          .append(pointer.isEmpty() ? "(document)" : pointer)
          .append(": ")
          .append(violation.path("code").asString());
      JsonNode position = violation.path("position");
      if (position.isObject()) {
        out.append(" at byte ")
            .append(position.path("byteOffset").asString())
            .append(" (line ")
            .append(position.path("line").asString())
            .append(", column ")
            .append(position.path("column").asString())
            .append(')');
      }
      out.append('\n');
    }
    return out.toString();
  }

  /** One line per note: issuer, code, and the key's {@code kid} or position, or the definition. */
  static String notes(JsonNode notes, String indent) {
    StringBuilder out = new StringBuilder();
    for (JsonNode note : notes) {
      out.append(indent);
      if (note.hasNonNull("issuer")) {
        out.append(note.path("issuer").asString()).append(": ");
      }
      out.append(note.path("code").asString());
      if (note.hasNonNull("kid")) {
        out.append(" kid ").append(note.path("kid").asString());
      }
      if (note.hasNonNull("position")) {
        out.append(" position ").append(note.path("position").asString());
      }
      JsonNode definition = note.path("definition");
      if (definition.isObject()) {
        out.append(" definition ")
            .append(definition.path("id").asString())
            .append(" (")
            .append(digest(definition.path("digest")))
            .append(')');
      }
      out.append('\n');
    }
    return out.toString();
  }

  /** One line per issue of {@code DRAFT_FAILED}: issuer, code, and cause, status or kid. */
  static String issues(JsonNode issues, String indent) {
    StringBuilder out = new StringBuilder();
    for (JsonNode issue : issues) {
      out.append(indent)
          .append(issue.path("issuer").asString())
          .append(": ")
          .append(issue.path("code").asString());
      for (String member : new String[] {"cause", "status", "kid"}) {
        if (issue.hasNonNull(member)) {
          out.append(' ').append(member).append(' ').append(issue.path(member).asString());
        }
      }
      out.append('\n');
    }
    return out.toString();
  }

  /** A diff in the API's JSON form (PROJ-4), readable by a person. */
  static String diff(JsonNode diff, String indent) {
    StringBuilder out = new StringBuilder();
    out.append(indent).append("From: ").append(side(diff.path("from"))).append('\n');
    out.append(indent).append("To: ").append(side(diff.path("to"))).append('\n');
    out.append(indent)
        .append("Same policy: ")
        .append(diff.path("samePolicy").asBoolean() ? "yes" : "no, different policies")
        .append('\n');
    out.append(indent)
        .append("Digests equal: ")
        .append(diff.path("digestsEqual").asBoolean() ? "yes" : "no")
        .append('\n');
    JsonNode changes = diff.path("changes");
    if (diff.path("noChangeInContent").asBoolean() || changes.isEmpty()) {
      out.append(indent).append("No change in content\n");
      return out.toString();
    }
    out.append(indent).append("Changes:\n");
    for (JsonNode change : changes) {
      out.append(indent)
          .append(INDENT)
          .append(change.path("kind").asString())
          .append(' ')
          .append(change.path("location").asString())
          .append(": ");
      JsonNode oldValue = change.path("oldValue");
      JsonNode newValue = change.path("newValue");
      if (oldValue.isObject() && newValue.isObject()) {
        out.append(value(oldValue)).append(" -> ").append(value(newValue));
      } else if (newValue.isObject()) {
        out.append(value(newValue));
      } else {
        out.append(value(oldValue));
      }
      out.append('\n');
    }
    return out.toString();
  }

  private static String side(JsonNode side) {
    return side.path("id").asString() + " (" + digest(side.path("digest")) + ")";
  }

  private static String value(JsonNode value) {
    String source = value.path("source").asString();
    if (!value.has("value")) {
      return "not set";
    }
    String json = CliJson.compact(value.path("value"));
    return source.equals("specification-default") ? json + " (specification default)" : json;
  }

  /** The metadata of a stored version (AC-23). */
  static String version(JsonNode version, String indent) {
    return indent
        + "id: "
        + version.path("id").asString()
        + '\n'
        + indent
        + "version: "
        + version.path("version").asString()
        + '\n'
        + indent
        + "digest: "
        + digest(version.path("digest"))
        + '\n'
        + indent
        + "kind: "
        + version.path("kind").asString()
        + '\n'
        + indent
        + "added at: "
        + version.path("addedAt").asString()
        + '\n';
  }
}
