package org.openfitnessframework.off.evaluator.server.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;
import org.openfitnessframework.off.evaluator.resolve.ResolverSettings;

/** PROJ-6, AC-1, AC-2, AC-3: the resolver's settings. */
class ResolveConfigurationTest {

  private static final FetchRules RULES = FetchRules.of(List.of("ofc.internal"), List.of());

  private static ResolverSettings read(Map<String, String> environment) {
    return ResolveConfiguration.fromEnvironment(environment, RULES);
  }

  @Test
  void nothingSetMeansNoNetworkSourcesAndTheDefaults() {
    ResolverSettings settings = read(Map.of("OVA_OFC_BASE_URL", " "));
    assertThat(settings.hasNetworkSources()).isFalse();
    assertThat(settings.fetchTimeout()).isEqualTo(Duration.ofSeconds(30));
    assertThat(settings.parallelism()).isEqualTo(64);
    assertThat(settings.deadline()).isEqualTo(Duration.ofMinutes(2));
    assertThat(settings.cacheBytes()).isEqualTo(67_108_864L);
  }

  @Test
  void readsBasesInOrderAndTheLimits() {
    ResolverSettings settings =
        read(
            Map.of(
                "OVA_OFC_BASE_URL", "http://ofc.internal:8080/",
                "OVA_FETCH_MIRRORS", "https://m1.example/ofc/, https://m2.example/",
                "OVA_FETCH_ID_PREFIXES", "https://a.example/reports/",
                "OVA_FETCH_TIMEOUT", "PT10S",
                "OVA_FETCH_PARALLELISM", "8",
                "OVA_RESOLVE_DEADLINE", "90",
                "OVA_FETCH_CACHE_BYTES", "1048576"));
    assertThat(settings.ofc()).hasToString("http://ofc.internal/");
    assertThat(settings.mirrors())
        .extracting(Object::toString)
        .containsExactly("https://m1.example/ofc/", "https://m2.example/");
    assertThat(settings.idPrefixes())
        .extracting(Object::toString)
        .containsExactly("https://a.example/reports/");
    assertThat(settings.fetchTimeout()).isEqualTo(Duration.ofSeconds(10));
    assertThat(settings.parallelism()).isEqualTo(8);
    assertThat(settings.deadline()).isEqualTo(Duration.ofSeconds(90));
    assertThat(settings.cacheBytes()).isEqualTo(1_048_576L);
  }

  @Test
  void refusesUnusableUrlsAndNamesTheSetting() {
    Map<String, String> bad =
        Map.of(
            "OVA_OFC_BASE_URL", "https://ofc.example/ofc",
            "OVA_FETCH_MIRRORS", "https://m1.example/,http://m2.example/",
            "OVA_FETCH_ID_PREFIXES", "https://a.example/?x=1");
    for (Map.Entry<String, String> e : bad.entrySet()) {
      assertThatThrownBy(() -> read(Map.of(e.getKey(), e.getValue())))
          .as(e.getKey())
          .isInstanceOf(ConfigurationException.class)
          .hasMessageStartingWith(e.getKey());
    }
    assertThatThrownBy(
            () -> read(Map.of("OVA_FETCH_MIRRORS", "https://m1.example/,http://m2.example/")))
        .hasMessage(
            "OVA_FETCH_MIRRORS: entry 2: http is only allowed for hosts on OVA_FETCH_ALLOWED_HOSTS");
    assertThatThrownBy(() -> read(Map.of("OVA_FETCH_MIRRORS", "https://m1.example/,,")))
        .hasMessage("OVA_FETCH_MIRRORS: entry 2 is empty");
    assertThatThrownBy(() -> read(Map.of("OVA_FETCH_ID_PREFIXES", "https://u:p@a.example/")))
        .hasMessage("OVA_FETCH_ID_PREFIXES: entry 1: the URL must not contain user information");
    assertThatThrownBy(() -> read(Map.of("OVA_OFC_BASE_URL", "https://ofc.example/#x")))
        .hasMessage("OVA_OFC_BASE_URL: the URL must not have a fragment");
  }

  @Test
  void refusesMalformedOrNonPositiveLimits() {
    for (String name :
        List.of(
            "OVA_FETCH_TIMEOUT",
            "OVA_FETCH_PARALLELISM",
            "OVA_RESOLVE_DEADLINE",
            "OVA_FETCH_CACHE_BYTES")) {
      for (String value : List.of("0", "-1", "soon", "1.5", "99999999999999999999")) {
        assertThatThrownBy(() -> read(Map.of(name, value)))
            .as(name + "=" + value)
            .isInstanceOf(ConfigurationException.class)
            .hasMessageStartingWith(name);
      }
    }
    assertThatThrownBy(() -> read(Map.of("OVA_FETCH_TIMEOUT", "PT0S")))
        .hasMessage("OVA_FETCH_TIMEOUT must be longer than zero");
    assertThatThrownBy(() -> read(Map.of("OVA_FETCH_PARALLELISM", "3000000000")))
        .hasMessageStartingWith("OVA_FETCH_PARALLELISM must be a whole number greater than zero");
  }
}
