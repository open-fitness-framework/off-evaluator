package org.openfitnessframework.off.evaluator.server.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openfitnessframework.off.evaluator.db.DatabaseSettings;

class DatabaseConfigurationTest {

  @TempDir Path dir;

  private Map<String, String> environment(String passwordFileContent) throws IOException {
    Path file = dir.resolve("password");
    Files.writeString(file, passwordFileContent);
    Map<String, String> env = new HashMap<>();
    env.put("OVA_DATABASE_URL", "jdbc:postgresql://db:5432/ova");
    env.put("OVA_DATABASE_USER", "ova");
    env.put("OVA_DATABASE_PASSWORD_FILE", file.toString());
    return env;
  }

  @ParameterizedTest
  @ValueSource(strings = {"test-only", "test-only\n", "test-only\r\n"})
  void readsSettingsAndIgnoresOneTrailingLineBreak(String content) throws IOException {
    DatabaseSettings settings = DatabaseConfiguration.fromEnvironment(environment(content));

    assertThat(settings)
        .isEqualTo(new DatabaseSettings("jdbc:postgresql://db:5432/ova", "ova", "test-only"));
  }

  @Test
  void keepsAllButOneTrailingLineBreak() throws IOException {
    assertThat(DatabaseConfiguration.fromEnvironment(environment("test-only\n\n")).password())
        .isEqualTo("test-only\n");
  }

  @ParameterizedTest
  @ValueSource(strings = {"OVA_DATABASE_URL", "OVA_DATABASE_USER", "OVA_DATABASE_PASSWORD_FILE"})
  void namesAMissingSetting(String name) throws IOException {
    Map<String, String> env = environment("test-only");
    env.remove(name);

    assertThatThrownBy(() -> DatabaseConfiguration.fromEnvironment(env))
        .isInstanceOf(ConfigurationException.class)
        .hasMessage(name + " is not set");
  }

  @Test
  void treatsABlankSettingAsMissing() throws IOException {
    Map<String, String> env = environment("test-only");
    env.put("OVA_DATABASE_USER", "  ");

    assertThatThrownBy(() -> DatabaseConfiguration.fromEnvironment(env))
        .hasMessage("OVA_DATABASE_USER is not set");
  }

  @Test
  void rejectsAnUrlThatIsNotPostgresJdbc() throws IOException {
    Map<String, String> env = environment("test-only");
    env.put("OVA_DATABASE_URL", "postgres://ova:test@db/ova");

    assertThatThrownBy(() -> DatabaseConfiguration.fromEnvironment(env))
        .isInstanceOf(ConfigurationException.class)
        .hasMessageContaining("OVA_DATABASE_URL")
        .hasMessageNotContaining("test@");
  }

  @Test
  void reportsAnUnreadablePasswordFileWithoutContent() throws IOException {
    Map<String, String> env = environment("test-only");
    env.put("OVA_DATABASE_PASSWORD_FILE", dir.resolve("missing").toString());

    assertThatThrownBy(() -> DatabaseConfiguration.fromEnvironment(env))
        .isInstanceOf(ConfigurationException.class)
        .hasMessageStartingWith("OVA_DATABASE_PASSWORD_FILE: the file ")
        .hasMessageEndingWith(" cannot be read");
  }

  @Test
  void rejectsAnEmptyPasswordFile() throws IOException {
    Map<String, String> env = environment("\n");

    assertThatThrownBy(() -> DatabaseConfiguration.fromEnvironment(env))
        .isInstanceOf(ConfigurationException.class)
        .hasMessageEndingWith(" is empty");
  }
}
