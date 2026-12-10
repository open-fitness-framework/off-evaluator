package org.openfitnessframework.off.evaluator.conformance;

import java.util.List;
import java.util.stream.Collectors;
import org.openfitnessframework.off.core.Violation;

/** Invalid case content or arguments: exit {@code 2} (AC-21). */
final class CaseException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  CaseException(String message) {
    super(message, null, false, false);
  }

  /** With off-core's violation codes and pointers (never their messages, which quote content). */
  static CaseException of(String message, List<Violation> violations) {
    return new CaseException(
        message
            + ": "
            + violations.stream()
                .map(v -> v.code().name() + (v.pointer().isEmpty() ? "" : " at " + v.pointer()))
                .collect(Collectors.joining(", ")));
  }
}
