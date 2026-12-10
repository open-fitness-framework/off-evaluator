package org.openfitnessframework.off.evaluator.server.cli;

import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

/** Reads the API's answers and writes the JSON of the {@code ova policy} commands. */
final class CliJson {

  /** Strict: duplicate members and trailing content make an answer unreadable; numbers kept. */
  static final JsonMapper MAPPER =
      JsonMapper.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
          .build();

  private static final String INDENT = "  ";

  private CliJson() {}

  /**
   * Parses bytes.
   *
   * @param bytes the bytes
   * @return the JSON, or {@code null} if the bytes are not one JSON value
   */
  static @Nullable JsonNode parse(byte[] bytes) {
    try {
      return MAPPER.readTree(bytes);
    } catch (JacksonException e) {
      return null;
    }
  }

  /** One line of compact JSON with a line break. */
  static byte[] line(JsonNode node) {
    byte[] json = MAPPER.writeValueAsBytes(node);
    byte[] line = new byte[json.length + 1];
    System.arraycopy(json, 0, line, 0, json.length);
    line[json.length] = '\n';
    return line;
  }

  /** Compact JSON of a value, for texts. */
  static String compact(JsonNode node) {
    return MAPPER.writeValueAsString(node);
  }

  /**
   * JSON with two-space indentation, every member and element on a line of its own, and one
   * trailing line break (AC-19).
   */
  static byte[] indented(JsonNode node) {
    StringBuilder out = new StringBuilder();
    write(out, node, 0);
    out.append('\n');
    return out.toString().getBytes(StandardCharsets.UTF_8);
  }

  private static void write(StringBuilder out, JsonNode node, int depth) {
    if (node.isObject() && !node.isEmpty()) {
      out.append("{\n");
      Iterator<Map.Entry<String, JsonNode>> members = node.properties().iterator();
      while (members.hasNext()) {
        Map.Entry<String, JsonNode> member = members.next();
        out.append(INDENT.repeat(depth + 1)).append(MAPPER.writeValueAsString(member.getKey()));
        out.append(": ");
        write(out, member.getValue(), depth + 1);
        out.append(members.hasNext() ? ",\n" : "\n");
      }
      out.append(INDENT.repeat(depth)).append('}');
    } else if (node.isArray() && !node.isEmpty()) {
      out.append("[\n");
      Iterator<JsonNode> elements = node.values().iterator();
      while (elements.hasNext()) {
        out.append(INDENT.repeat(depth + 1));
        write(out, elements.next(), depth + 1);
        out.append(elements.hasNext() ? ",\n" : "\n");
      }
      out.append(INDENT.repeat(depth)).append(']');
    } else {
      out.append(MAPPER.writeValueAsString(node));
    }
  }
}
