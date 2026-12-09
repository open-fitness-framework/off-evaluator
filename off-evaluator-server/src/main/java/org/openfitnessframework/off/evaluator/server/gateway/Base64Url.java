package org.openfitnessframework.off.evaluator.server.gateway;

import java.util.Base64;
import java.util.Optional;

/** Strict base64url without padding (RFC 7515, Section 2). */
final class Base64Url {

  private Base64Url() {}

  /**
   * Decodes base64url text without padding.
   *
   * @param text the text
   * @return the bytes; empty if the text has other characters, padding or an impossible length
   */
  static Optional<byte[]> decode(String text) {
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      boolean ok =
          (c >= 'A' && c <= 'Z')
              || (c >= 'a' && c <= 'z')
              || (c >= '0' && c <= '9')
              || c == '-'
              || c == '_';
      if (!ok) {
        return Optional.empty();
      }
    }
    if (text.length() % 4 == 1) {
      return Optional.empty();
    }
    try {
      return Optional.of(Base64.getUrlDecoder().decode(text));
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
  }
}
