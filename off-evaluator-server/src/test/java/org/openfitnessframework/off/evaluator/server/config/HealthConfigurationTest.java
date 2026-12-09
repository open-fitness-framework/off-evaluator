package org.openfitnessframework.off.evaluator.server.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** PROJ-3 AC-10, AC-11, AC-13, EC-2: the settings of {@code /health}. */
class HealthConfigurationTest {

  @TempDir Path dir;

  private final List<String> warnings = new ArrayList<>();

  private static String token() {
    // made at test time, not a real secret
    return "test-health-" + UUID.randomUUID();
  }

  @Test
  void readsTheTokenFromTheFileWithoutOneTrailingLineBreak() throws IOException {
    String token = token();
    Path file = Files.writeString(dir.resolve("health-token"), token + "\n");

    HealthSettings settings =
        HealthConfiguration.fromEnvironment(
            Map.of("HEALTH_TOKEN_FILE", file.toString()), warnings::add);

    assertThat(settings.token()).isEqualTo(token.getBytes(StandardCharsets.UTF_8));
    assertThat(warnings).isEmpty();
    assertThat(settings.toString()).doesNotContain(token).contains("token=set");
  }

  @Test
  void aHealthTokenVariableStopsTheStartWithoutShowingIt() {
    String token = token();
    assertThatThrownBy(
            () -> HealthConfiguration.fromEnvironment(Map.of("HEALTH_TOKEN", token), warnings::add))
        .isInstanceOf(ConfigurationException.class)
        .hasMessageContaining("HEALTH_TOKEN_FILE")
        .message()
        .doesNotContain(token);
  }

  @Test
  void withoutAUsableFileThereIsNoTokenAndAWarning() throws IOException {
    Path empty = Files.writeString(dir.resolve("empty"), "\n");
    for (Map<String, String> environment :
        List.of(
            Map.<String, String>of(),
            Map.of("HEALTH_TOKEN_FILE", " "),
            Map.of("HEALTH_TOKEN_FILE", dir.resolve("missing").toString()),
            Map.of("HEALTH_TOKEN_FILE", empty.toString()),
            Map.of("HEALTH_TOKEN_FILE", dir.toString()))) {
      warnings.clear();
      HealthSettings settings = HealthConfiguration.fromEnvironment(environment, warnings::add);
      assertThat(settings.token()).as(environment.toString()).isEmpty();
      assertThat(warnings)
          .as(environment.toString())
          .singleElement(org.assertj.core.api.InstanceOfAssertFactories.STRING)
          .startsWith("HEALTH_TOKEN_FILE")
          .endsWith("/health answers 401");
    }
  }

  @Test
  void versionAndCommitComeFromTheImage() {
    HealthSettings settings =
        HealthConfiguration.fromEnvironment(
            Map.of("OVA_VERSION", "1.2.3", "OVA_COMMIT", "0123abc"), warnings::add);
    assertThat(settings.version()).isEqualTo("1.2.3");
    assertThat(settings.commit()).isEqualTo("0123abc");

    HealthSettings outside = HealthConfiguration.fromEnvironment(Map.of(), warnings::add);
    assertThat(outside.version()).isEqualTo("unknown");
    assertThat(outside.commit()).isEqualTo("unknown");
  }

  @Test
  void settingsCompareByValue() {
    HealthSettings a = new HealthSettings(new byte[] {1}, "v", "c");
    assertThat(a)
        .isEqualTo(new HealthSettings(new byte[] {1}, "v", "c"))
        .hasSameHashCodeAs(new HealthSettings(new byte[] {1}, "v", "c"));
    assertThat(a).isNotEqualTo(new HealthSettings(new byte[] {2}, "v", "c"));
    assertThat(new HealthSettings(new byte[0], "v", "c").toString()).contains("token=none");
  }
}
