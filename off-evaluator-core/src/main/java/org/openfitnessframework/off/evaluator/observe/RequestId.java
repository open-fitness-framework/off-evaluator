package org.openfitnessframework.off.evaluator.observe;

import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The rule for request ids (PROJ-13, AC-8): 1 to 128 characters from {@code [A-Za-z0-9._-]}, the
 * same rule as the OFC's. A value that breaks it is never logged, returned or sent.
 */
public final class RequestId {

  /** Name of the request id in the log context and in every log line. */
  public static final String LOG_KEY = "requestId";

  /** The HTTP header that carries it. */
  public static final String HEADER = "X-Request-Id";

  private static final Pattern VALID = Pattern.compile("[A-Za-z0-9._-]{1,128}");

  private RequestId() {}

  /**
   * Tells whether a value is a request id.
   *
   * @param value the value, {@code null} if there is none
   * @return {@code true} if it follows the rule
   */
  public static boolean isValid(@Nullable String value) {
    return value != null && VALID.matcher(value).matches();
  }
}
