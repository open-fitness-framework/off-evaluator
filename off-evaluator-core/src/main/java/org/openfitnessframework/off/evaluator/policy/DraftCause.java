package org.openfitnessframework.off.evaluator.policy;

import org.openfitnessframework.off.evaluator.fetch.FetchFailure;

/** The {@code cause} of an unavailable JWKS or directory (PROJ-8, AC-19). */
final class DraftCause {

  static final String TIMEOUT = "timeout";
  static final String CONNECTION = "connection";
  static final String REFUSED = "refused";
  static final String STATUS = "status";

  private DraftCause() {}

  /**
   * The cause of a failed fetch.
   *
   * @param failure why the fetch failed
   * @return {@code timeout}, {@code connection}, {@code refused} or {@code status}
   */
  static String of(FetchFailure failure) {
    return switch (failure) {
      case TIMEOUT -> TIMEOUT;
      case URL_REFUSED, ADDRESS_REFUSED -> REFUSED;
      case REDIRECT, HTTP_STATUS -> STATUS;
      case UNRESOLVABLE, CONNECT_FAILED, TLS_FAILED, MALFORMED_RESPONSE, TOO_LARGE -> CONNECTION;
    };
  }
}
