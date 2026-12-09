package org.openfitnessframework.off.evaluator.server.gateway;

import java.util.Objects;

/** The outcome of checking a request's token. */
public sealed interface Authentication {

  /**
   * The token is valid.
   *
   * @param caller who calls
   */
  record Authenticated(Caller caller) implements Authentication {
    /** Checks that nothing is missing. */
    public Authenticated {
      Objects.requireNonNull(caller, "caller");
    }
  }

  /**
   * The token is missing or refused; every refusal is answered the same way.
   *
   * @param check the check that failed, for the log only
   */
  record Refused(String check) implements Authentication {
    /** Checks that nothing is missing. */
    public Refused {
      Objects.requireNonNull(check, "check");
    }
  }

  /** No gateway JWKS younger than the maximum age is available; the token cannot be checked. */
  record KeysUnavailable() implements Authentication {}
}
