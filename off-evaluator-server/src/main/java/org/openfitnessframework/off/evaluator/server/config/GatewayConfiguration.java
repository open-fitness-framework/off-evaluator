package org.openfitnessframework.off.evaluator.server.config;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;
import org.openfitnessframework.off.evaluator.server.gateway.GatewaySettings;

/**
 * Reads the gateway settings (AC-1): {@code OVA_GATEWAY_ISSUER}, {@code OVA_GATEWAY_AUDIENCE} and
 * {@code OVA_GATEWAY_JWKS_URL} all or none, plus the optional claim names, role values and the
 * maximum age of the JWKS.
 */
public final class GatewayConfiguration {

  /** Required {@code iss}. */
  public static final String ISSUER = "OVA_GATEWAY_ISSUER";

  /** Required {@code aud}. */
  public static final String AUDIENCE = "OVA_GATEWAY_AUDIENCE";

  /** URL of the gateway's JWKS. */
  public static final String JWKS_URL = "OVA_GATEWAY_JWKS_URL";

  /** Name of the role claim. */
  public static final String ROLE_CLAIM = "OVA_GATEWAY_ROLE_CLAIM";

  /** Name of the organisation claim. */
  public static final String ORG_CLAIM = "OVA_GATEWAY_ORG_CLAIM";

  /** Value of the role {@code ova:evaluate}. */
  public static final String EVALUATE_ROLE = "OVA_GATEWAY_EVALUATE_ROLE";

  /** Value of the role {@code ova:policy-admin}. */
  public static final String POLICY_ADMIN_ROLE = "OVA_GATEWAY_POLICY_ADMIN_ROLE";

  /** How long a fetched JWKS is used: an ISO 8601 duration or whole seconds. */
  public static final String JWKS_MAX_AGE = "OVA_GATEWAY_JWKS_MAX_AGE";

  private GatewayConfiguration() {}

  /**
   * Builds the gateway settings from the given environment.
   *
   * @param environment environment variables
   * @param fetchRules the fetcher's rules, which decide whether an {@code http} URL is allowed
   * @return the settings; empty if none of the three required settings is set
   * @throws ConfigurationException if only some are set or a value is unusable
   */
  public static Optional<GatewaySettings> fromEnvironment(
      Map<String, String> environment, FetchRules fetchRules) {
    @Nullable String issuer = value(environment, ISSUER);
    @Nullable String audience = value(environment, AUDIENCE);
    @Nullable String jwksUrl = value(environment, JWKS_URL);
    if (issuer == null && audience == null && jwksUrl == null) {
      return Optional.empty();
    }
    List<String> missing = new ArrayList<>();
    if (issuer == null) {
      missing.add(ISSUER);
    }
    if (audience == null) {
      missing.add(AUDIENCE);
    }
    if (jwksUrl == null) {
      missing.add(JWKS_URL);
    }
    if (issuer == null || audience == null || jwksUrl == null) {
      throw new ConfigurationException(
          "set all of "
              + ISSUER
              + ", "
              + AUDIENCE
              + " and "
              + JWKS_URL
              + " or none; missing: "
              + String.join(", ", missing));
    }
    URI url;
    try {
      url = new URI(jwksUrl);
    } catch (URISyntaxException e) {
      throw new ConfigurationException(JWKS_URL + " is not a valid URL");
    }
    Optional<String> problem = fetchRules.urlProblem(url);
    if (problem.isPresent()) {
      throw new ConfigurationException(JWKS_URL + ": " + problem.get());
    }
    return Optional.of(
        new GatewaySettings(
            issuer,
            audience,
            url,
            orDefault(environment, ROLE_CLAIM, GatewaySettings.DEFAULT_ROLE_CLAIM),
            orDefault(environment, ORG_CLAIM, GatewaySettings.DEFAULT_ORGANISATION_CLAIM),
            orDefault(environment, EVALUATE_ROLE, GatewaySettings.DEFAULT_EVALUATE_ROLE),
            orDefault(environment, POLICY_ADMIN_ROLE, GatewaySettings.DEFAULT_POLICY_ADMIN_ROLE),
            maxAge(value(environment, JWKS_MAX_AGE))));
  }

  static Duration maxAge(@Nullable String value) {
    if (value == null) {
      return GatewaySettings.DEFAULT_JWKS_MAX_AGE;
    }
    Duration duration;
    try {
      duration =
          value.chars().allMatch(c -> c >= '0' && c <= '9') && value.length() <= 12
              ? Duration.ofSeconds(Long.parseLong(value))
              : Duration.parse(value);
    } catch (DateTimeParseException | ArithmeticException e) {
      throw new ConfigurationException(
          JWKS_MAX_AGE + " must be an ISO 8601 duration such as PT1H, or whole seconds");
    }
    if (duration.isNegative() || duration.isZero()) {
      throw new ConfigurationException(JWKS_MAX_AGE + " must be longer than zero");
    }
    return duration;
  }

  private static String orDefault(Map<String, String> environment, String name, String fallback) {
    @Nullable String value = value(environment, name);
    return value == null ? fallback : value;
  }

  private static @Nullable String value(Map<String, String> environment, String name) {
    @Nullable String value = environment.get(name);
    return value == null || value.isBlank() ? null : value.strip();
  }
}
