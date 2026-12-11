package org.openfitnessframework.off.evaluator.server.http;

import java.util.Locale;

/**
 * Every problem the API answers with. Status, title and detail live in the catalogue {@code
 * problems/catalogue.json} in resources; a test checks that both list the same codes, and that
 * {@code openapi.yaml} does too.
 */
public enum ProblemCode {
  /** 401: the token is missing or refused. */
  AUTHENTICATION_FAILED,
  /** 401: {@code /health} without the health token, or with another one. */
  HEALTH_TOKEN_REFUSED,
  /** 503: no gateway is configured. */
  GATEWAY_NOT_CONFIGURED,
  /** 503: no gateway JWKS younger than the maximum age. */
  GATEWAY_JWKS_UNAVAILABLE,
  /** 403: the token lacks the role. */
  ROLE_MISSING,
  /** 404: the organisation has no such version; 422 in a build (PROJ-11). */
  POLICY_NOT_FOUND,
  /** 400: {@code limit} outside 1 to 1000. */
  INVALID_LIMIT,
  /** 400: a damaged cursor, or one of another list or query. */
  INVALID_CURSOR,
  /** 400: a required query parameter is missing. */
  MISSING_PARAMETER,
  /** 400: a digest is not 64 lowercase hexadecimal characters. */
  INVALID_DIGEST,
  /** 409: other bytes under the same policy {@code id} and {@code version}. */
  VERSION_CONFLICT,
  /** 409: the bytes are a retired version. */
  POLICY_VERSION_RETIRED,
  /** 422: not a valid {@code TrustPolicy}. */
  POLICY_INVALID,
  /** 413: the body is larger than 16 MiB. */
  POLICY_TOO_LARGE,
  /** 415: the body is not {@code application/json}. */
  UNSUPPORTED_MEDIA_TYPE,
  /** 400: a {@code multipart/form-data} body without exactly one {@code request} part. */
  INVALID_BODY,
  /** 400: {@code decidedAt} is not one timestamp {@code YYYY-MM-DDTHH:MM:SSZ}. */
  INVALID_DECIDED_AT,
  /** 413: the evaluation body is larger than the limit, or has too many files. */
  REQUEST_TOO_LARGE,
  /** 422: the request's {@code evaluatedAt} is more than 60 seconds in the future. */
  EVALUATED_AT_IN_FUTURE,
  /** 422: {@code decidedAt} is earlier than the request's {@code evaluatedAt}. */
  DECIDED_AT_BEFORE_EVALUATED_AT,
  /** 503: the instance has no room for another evaluation right now. */
  EVALUATION_CAPACITY,
  /** 400: a policy draft request breaks the request rules (PROJ-8). */
  DRAFT_REQUEST_INVALID,
  /** 413: the draft request body is larger than 1 MiB (PROJ-8). */
  DRAFT_TOO_LARGE,
  /** 422: an issuer of a policy draft cannot be completed (PROJ-8). */
  DRAFT_FAILED,
  /** 503: the policy store cannot be reached. */
  STORE_UNAVAILABLE,
  /** 500: an unexpected error. */
  INTERNAL_ERROR,
  /** 422: a build body, its profile or the request built from them is not valid (PROJ-11). */
  BUILD_INVALID,
  /** 503: no OFC is configured, so a build cannot discover reports (PROJ-11). */
  OFC_NOT_CONFIGURED,
  /** 503: the OFC could not be searched completely (PROJ-11). */
  OFC_UNAVAILABLE,
  /** 422: the named trust policy version is retired (PROJ-11). */
  POLICY_RETIRED,
  /** 422: no source holds the profile, or no profile serves the purpose (PROJ-11). */
  PROFILE_NOT_FOUND,
  /** 422: several profile versions serve the purpose (PROJ-11). */
  PROFILE_AMBIGUOUS,
  /** 422: open trust left no issuer with a usable key (PROJ-12). */
  OPEN_TRUST_NO_ISSUER,
  /** 422: the generated open-trust policy is a retired version of the organisation (PROJ-12). */
  OPEN_TRUST_RETIRED;

  /**
   * Returns the code in kebab case, the last segment of the problem type.
   *
   * @return e.g. {@code role-missing}
   */
  public String kebab() {
    return name().toLowerCase(Locale.ROOT).replace('_', '-');
  }
}
