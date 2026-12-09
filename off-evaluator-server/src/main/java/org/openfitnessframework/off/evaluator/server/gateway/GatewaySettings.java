package org.openfitnessframework.off.evaluator.server.gateway;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;

/**
 * The settings of the OFF gateway whose tokens the OVA accepts.
 *
 * @param issuer the required {@code iss} ({@code OVA_GATEWAY_ISSUER})
 * @param audience the required {@code aud} ({@code OVA_GATEWAY_AUDIENCE})
 * @param jwksUrl where the gateway's public keys are ({@code OVA_GATEWAY_JWKS_URL})
 * @param roleClaim the claim holding the roles ({@code OVA_GATEWAY_ROLE_CLAIM})
 * @param organisationClaim the claim holding the organisation ({@code OVA_GATEWAY_ORG_CLAIM})
 * @param evaluateRole the value of the role {@code ova:evaluate} ({@code
 *     OVA_GATEWAY_EVALUATE_ROLE})
 * @param policyAdminRole the value of the role {@code ova:policy-admin} ({@code
 *     OVA_GATEWAY_POLICY_ADMIN_ROLE})
 * @param jwksMaxAge how long a fetched JWKS is used ({@code OVA_GATEWAY_JWKS_MAX_AGE})
 */
public record GatewaySettings(
    String issuer,
    String audience,
    URI jwksUrl,
    String roleClaim,
    String organisationClaim,
    String evaluateRole,
    String policyAdminRole,
    Duration jwksMaxAge) {

  /** Default of {@code OVA_GATEWAY_ROLE_CLAIM}. */
  public static final String DEFAULT_ROLE_CLAIM = "roles";

  /** Default of {@code OVA_GATEWAY_ORG_CLAIM}. */
  public static final String DEFAULT_ORGANISATION_CLAIM = "org";

  /** Default of {@code OVA_GATEWAY_EVALUATE_ROLE}. */
  public static final String DEFAULT_EVALUATE_ROLE = "ova:evaluate";

  /** Default of {@code OVA_GATEWAY_POLICY_ADMIN_ROLE}. */
  public static final String DEFAULT_POLICY_ADMIN_ROLE = "ova:policy-admin";

  /** Default of {@code OVA_GATEWAY_JWKS_MAX_AGE}. */
  public static final Duration DEFAULT_JWKS_MAX_AGE = Duration.ofHours(1);

  /** Checks that nothing is missing. */
  public GatewaySettings {
    Objects.requireNonNull(issuer, "issuer");
    Objects.requireNonNull(audience, "audience");
    Objects.requireNonNull(jwksUrl, "jwksUrl");
    Objects.requireNonNull(roleClaim, "roleClaim");
    Objects.requireNonNull(organisationClaim, "organisationClaim");
    Objects.requireNonNull(evaluateRole, "evaluateRole");
    Objects.requireNonNull(policyAdminRole, "policyAdminRole");
    Objects.requireNonNull(jwksMaxAge, "jwksMaxAge");
  }
}
