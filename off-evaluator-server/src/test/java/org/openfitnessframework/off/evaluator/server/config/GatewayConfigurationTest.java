package org.openfitnessframework.off.evaluator.server.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;
import org.openfitnessframework.off.evaluator.server.gateway.GatewaySettings;

/** AC-1, AC-40: gateway and fetch settings, all or none, with their defaults. */
class GatewayConfigurationTest {

  private static final FetchRules RULES = FetchRules.of(List.of("gateway.internal"), List.of());

  private static Map<String, String> all() {
    Map<String, String> env = new HashMap<>();
    env.put("OVA_GATEWAY_ISSUER", "https://gateway.example");
    env.put("OVA_GATEWAY_AUDIENCE", "off-evaluator");
    env.put("OVA_GATEWAY_JWKS_URL", "https://gateway.example/jwks.json");
    return env;
  }

  @Test
  void noneOfTheThreeMeansNoGateway() {
    assertThat(GatewayConfiguration.fromEnvironment(Map.of(), RULES)).isEmpty();
    assertThat(GatewayConfiguration.fromEnvironment(Map.of("OVA_GATEWAY_ISSUER", " "), RULES))
        .isEmpty();
  }

  @Test
  void allThreeWithDefaults() {
    GatewaySettings settings = GatewayConfiguration.fromEnvironment(all(), RULES).orElseThrow();
    assertThat(settings.issuer()).isEqualTo("https://gateway.example");
    assertThat(settings.audience()).isEqualTo("off-evaluator");
    assertThat(settings.jwksUrl().toString()).isEqualTo("https://gateway.example/jwks.json");
    assertThat(settings.roleClaim()).isEqualTo("roles");
    assertThat(settings.organisationClaim()).isEqualTo("org");
    assertThat(settings.evaluateRole()).isEqualTo("ova:evaluate");
    assertThat(settings.policyAdminRole()).isEqualTo("ova:policy-admin");
    assertThat(settings.jwksMaxAge()).isEqualTo(Duration.ofHours(1));
  }

  @Test
  void optionalSettingsOverrideTheDefaults() {
    Map<String, String> env = all();
    env.put("OVA_GATEWAY_ROLE_CLAIM", "groups");
    env.put("OVA_GATEWAY_ORG_CLAIM", "tenant");
    env.put("OVA_GATEWAY_EVALUATE_ROLE", "evaluator");
    env.put("OVA_GATEWAY_POLICY_ADMIN_ROLE", "admin");
    env.put("OVA_GATEWAY_JWKS_MAX_AGE", "PT15M");
    env.put("OVA_GATEWAY_JWKS_URL", "http://gateway.internal:8080/jwks.json");
    GatewaySettings settings = GatewayConfiguration.fromEnvironment(env, RULES).orElseThrow();
    assertThat(settings.roleClaim()).isEqualTo("groups");
    assertThat(settings.organisationClaim()).isEqualTo("tenant");
    assertThat(settings.evaluateRole()).isEqualTo("evaluator");
    assertThat(settings.policyAdminRole()).isEqualTo("admin");
    assertThat(settings.jwksMaxAge()).isEqualTo(Duration.ofMinutes(15));
    assertThat(GatewayConfiguration.maxAge("600")).isEqualTo(Duration.ofMinutes(10));
  }

  @Test
  void someButNotAllNamesTheMissingOnes() {
    Map<String, String> env = all();
    env.remove("OVA_GATEWAY_AUDIENCE");
    env.remove("OVA_GATEWAY_JWKS_URL");
    assertThatThrownBy(() -> GatewayConfiguration.fromEnvironment(env, RULES))
        .isInstanceOf(ConfigurationException.class)
        .hasMessageContaining("missing: OVA_GATEWAY_AUDIENCE, OVA_GATEWAY_JWKS_URL");
    assertThatThrownBy(
            () -> GatewayConfiguration.fromEnvironment(Map.of("OVA_GATEWAY_AUDIENCE", "a"), RULES))
        .hasMessageContaining("missing: OVA_GATEWAY_ISSUER, OVA_GATEWAY_JWKS_URL");
  }

  @Test
  void refusesUnusableJwksUrls() {
    for (String url :
        List.of(
            "/jwks.json",
            "ftp://gateway.example/jwks.json",
            "http://gateway.example/jwks.json",
            "https://exa mple",
            "file:///etc/passwd")) {
      Map<String, String> env = all();
      env.put("OVA_GATEWAY_JWKS_URL", url);
      assertThatThrownBy(() -> GatewayConfiguration.fromEnvironment(env, RULES))
          .as(url)
          .isInstanceOf(ConfigurationException.class)
          .hasMessageStartingWith("OVA_GATEWAY_JWKS_URL");
    }
  }

  @Test
  void refusesUnusableMaximumAges() {
    for (String value : List.of("1h", "-PT1H", "PT0S", "0", "P", "9999999999999999")) {
      assertThatThrownBy(() -> GatewayConfiguration.maxAge(value))
          .as(value)
          .isInstanceOf(ConfigurationException.class)
          .hasMessageStartingWith("OVA_GATEWAY_JWKS_MAX_AGE");
    }
  }

  @Test
  void readsTheFetchSettings(@TempDir Path dir) throws IOException {
    FetchRules rules =
        FetchConfiguration.fromEnvironment(
            Map.of("OVA_FETCH_ALLOWED_HOSTS", "gateway.internal, ofc.internal"));
    assertThat(rules.allowedHosts()).containsExactlyInAnyOrder("gateway.internal", "ofc.internal");
    assertThat(FetchConfiguration.fromEnvironment(Map.of()).allowedHosts()).isEmpty();
    assertThat(
            FetchConfiguration.fromEnvironment(Map.of("OVA_FETCH_CA_FILE", " "))
                .extraCertificates())
        .isEmpty();

    Path empty = Files.writeString(dir.resolve("empty.pem"), "");
    assertThatThrownBy(
            () -> FetchConfiguration.fromEnvironment(Map.of("OVA_FETCH_CA_FILE", empty.toString())))
        .isInstanceOf(ConfigurationException.class)
        .hasMessageStartingWith("OVA_FETCH_CA_FILE: ");
    assertThatThrownBy(
            () -> FetchConfiguration.fromEnvironment(Map.of("OVA_FETCH_CA_FILE", "bad\u0000path")))
        .isInstanceOf(ConfigurationException.class)
        .hasMessageContaining("not a valid path");
  }
}
