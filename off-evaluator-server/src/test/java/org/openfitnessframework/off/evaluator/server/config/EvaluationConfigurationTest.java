package org.openfitnessframework.off.evaluator.server.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.Test;

/** PROJ-7, AC-3, AC-22, AC-41, AC-47. */
class EvaluationConfigurationTest {

  @Test
  void defaults() {
    EvaluationConfiguration.Settings settings =
        EvaluationConfiguration.fromEnvironment(Map.of("OVA_DEFINITIONS_DIR", " "));
    assertThat(settings.evaluatorId()).isEqualTo("https://open-fitness-framework.org/ova");
    assertThat(settings.maxBodyBytes()).isEqualTo(67_108_864L);
    assertThat(settings.memoryBytes()).isEqualTo(83_886_080L);
    assertThat(settings.maxTotalBytes()).isEqualTo(67_108_864L);
    assertThat(settings.definitions().size()).isZero();
  }

  @Test
  void values() {
    EvaluationConfiguration.Settings settings =
        EvaluationConfiguration.fromEnvironment(
            Map.of(
                "OVA_EVALUATOR_ID", "urn:example:ova",
                "OVA_EVALUATION_MAX_BODY_BYTES", "1000",
                "OVA_EVALUATION_MEMORY_BYTES", "300000000",
                "OVA_EVALUATION_MAX_TOTAL_BYTES", "268435456"));
    assertThat(settings.evaluatorId()).isEqualTo("urn:example:ova");
    assertThat(settings.maxBodyBytes()).isEqualTo(1000);
    assertThat(settings.memoryBytes()).isEqualTo(300_000_000L);
    assertThat(settings.maxTotalBytes()).isEqualTo(268_435_456L);
  }

  @Test
  void theLeastBudgetIsTheTotalPlusARequest() {
    EvaluationConfiguration.Settings settings =
        EvaluationConfiguration.fromEnvironment(
            Map.of(
                "OVA_EVALUATION_MAX_TOTAL_BYTES", "16777216",
                "OVA_EVALUATION_MEMORY_BYTES", "33554432",
                "OVA_EVALUATION_MAX_BODY_BYTES", "33554432"));
    assertThat(settings.maxTotalBytes()).isEqualTo(16_777_216L);
    assertThat(settings.memoryBytes()).isEqualTo(33_554_432L);
    // a larger total needs a larger budget than the default
    assertThatThrownBy(() ->
            EvaluationConfiguration.fromEnvironment(
                Map.of("OVA_EVALUATION_MAX_TOTAL_BYTES", "134217728")))
        .isInstanceOf(ConfigurationException.class)
        .hasMessageStartingWith("OVA_EVALUATION_MEMORY_BYTES");
  }

  @Test
  void refusals() {
    for (Map<String, String> env :
        java.util.List.<Map<String, String>>of(
            Map.of("OVA_EVALUATOR_ID", "relative/path"),
            Map.of("OVA_EVALUATION_MAX_BODY_BYTES", "-1"),
            Map.of("OVA_EVALUATION_MAX_BODY_BYTES", "0"),
            Map.of("OVA_EVALUATION_MAX_BODY_BYTES", "12345678901234567890"),
            Map.of("OVA_EVALUATION_MEMORY_BYTES", "83886079"),
            Map.of("OVA_EVALUATION_MAX_BODY_BYTES", "83886081"),
            Map.of("OVA_EVALUATION_MAX_TOTAL_BYTES", "0"),
            Map.of("OVA_EVALUATION_MAX_TOTAL_BYTES", "abc"),
            Map.of("OVA_EVALUATION_MAX_TOTAL_BYTES", "16777215"),
            Map.of("OVA_EVALUATION_MAX_TOTAL_BYTES", "268435457"),
            Map.of("OVA_DEFINITIONS_DIR", "/does/not/exist"),
            Map.of("OVA_DEFINITIONS_DIR", "bad\u0000path"))) {
      String name = env.keySet().iterator().next();
      assertThatThrownBy(() -> EvaluationConfiguration.fromEnvironment(env))
          .as(env.toString())
          .isInstanceOf(ConfigurationException.class)
          .hasMessageStartingWith(name);
    }
  }
}
