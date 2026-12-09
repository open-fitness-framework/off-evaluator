package org.openfitnessframework.off.evaluator.fetch;

/** Why a fetch failed. Every failure is final for that fetch; nothing is retried. */
public enum FetchFailure {
  /** The URL breaks the rules: not absolute, another scheme, {@code http} for a host not listed. */
  URL_REFUSED,
  /** The host name cannot be resolved. */
  UNRESOLVABLE,
  /** A resolved address is not public and the host is not on the allowlist. */
  ADDRESS_REFUSED,
  /** No connection to the checked address. */
  CONNECT_FAILED,
  /** The TLS handshake failed, e.g. an untrusted certificate or a wrong host name. */
  TLS_FAILED,
  /** The answer took longer than the time limit. */
  TIMEOUT,
  /** The answer is larger than the size limit. */
  TOO_LARGE,
  /** The answer is a redirect ({@code 3xx}); redirects are never followed. */
  REDIRECT,
  /** The answer has a status other than {@code 2xx} or {@code 3xx}. */
  HTTP_STATUS,
  /** The answer is not valid HTTP/1.1. */
  MALFORMED_RESPONSE
}
