package org.openfitnessframework.off.evaluator.server.http;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * An opaque paging cursor (AC-17, AC-18): base64url of a small JSON object with the list it belongs
 * to, a fingerprint of the query and the keyset position. A cursor of another list or query, or a
 * damaged one, is refused.
 */
final class Cursor {

  /** The list of policies. */
  static final String POLICIES = "policies";

  /** The list of a policy's versions. */
  static final String VERSIONS = "versions";

  private static final int MAX_LENGTH = 4096;

  private Cursor() {}

  /** The fingerprint of a query: SHA-256 of its parts, separated by U+0000. */
  static String fingerprint(String... parts) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      for (String part : parts) {
        digest.update(part.getBytes(StandardCharsets.UTF_8));
        digest.update((byte) 0);
      }
      return HexFormat.of().formatHex(digest.digest(), 0, 16);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  static String encode(String list, String query, String position) {
    ObjectNode node = Responses.JSON.createObjectNode();
    node.put("l", list);
    node.put("q", query);
    node.put("k", position);
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(Responses.JSON.writeValueAsBytes(node));
  }

  /**
   * Reads a cursor.
   *
   * @return the position; empty if the cursor is damaged or made for another list or query
   */
  static Optional<String> decode(String cursor, String list, String query) {
    if (cursor.isEmpty() || cursor.length() > MAX_LENGTH) {
      return Optional.empty();
    }
    JsonNode node;
    try {
      node = Responses.JSON.readTree(Base64.getUrlDecoder().decode(cursor));
    } catch (IllegalArgumentException | JacksonException e) {
      return Optional.empty();
    }
    if (node == null
        || !node.isObject()
        || !node.path("l").isString()
        || !node.path("q").isString()
        || !node.path("k").isString()
        || !node.path("l").asString().equals(list)
        || !node.path("q").asString().equals(query)) {
      return Optional.empty();
    }
    return Optional.of(node.path("k").asString());
  }
}
