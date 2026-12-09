package org.openfitnessframework.off.evaluator.server.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.Test;

/** PROJ-7, AC-3, AC-22, AC-41. */
class EvaluationConfigurationTest {

  @Test
  void defaults() {
    EvaluationConfiguration.Settings settings =
        EvaluationConfiguration.fromEnvironment(Map.of("OVA_DEFINITIONS_DIR", " "));
    assertThat(settings.evaluatorId()).isEqualTo("https://open-fitness-framework.org/ova");
    assertThat(settings.maxBodyBytes()).isEqualTo(67_108_864L);
    assertThat(settings.memoryBytes()).isEqualTo(285_212_672L);
    assertThat(settings.definitions().size()).isZero();
  }

  @Test
  void values() {
    EvaluationConfiguration.Settings settings =
        EvaluationConfiguration.fromEnvironment(
            Map.of(
                "OVA_EVALUATOR_ID", "urn:example:ova",
                "OVA_EVALUATION_MAX_BODY_BYTES", "1000",
                "OVA_EVALUATION_MEMORY_BYTES", "300000000"));
    assertThat(settings.evaluatorId()).isEqualTo("urn:example:ova");
    assertThat(settings.maxBodyBytes()).isEqualTo(1000);
    assertThat(settings.memoryBytes()).isEqualTo(300_000_000L);
  }

  @Test
  void refusals() {
    for (Map<String, String> env :
        java.util.List.<Map<String, String>>of(
            Map.of("OVA_EVALUATOR_ID", "relative/path"),
            Map.of("OVA_EVALUATION_MAX_BODY_BYTES", "-1"),
            Map.of("OVA_EVALUATION_MAX_BODY_BYTES", "0"),
            Map.of("OVA_EVALUATION_MAX_BODY_BYTES", "12345678901234567890"),
            Map.of("OVA_EVALUATION_MEMORY_BYTES", "285212671"),
            Map.of("OVA_EVALUATION_MAX_BODY_BYTES", "285212673"),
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
