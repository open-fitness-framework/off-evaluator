package org.openfitnessframework.off.evaluator.server.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.evaluator.db.DatabaseSettings;

/**
 * Reads the database settings from the environment (docs/operations.md, section 6): {@code
 * OVA_DATABASE_URL}, {@code OVA_DATABASE_USER} and {@code OVA_DATABASE_PASSWORD_FILE}, a file
 * holding the password. The password is never read from an environment variable.
 */
public final class DatabaseConfiguration {

  /** JDBC URL without credentials. */
  public static final String URL = "OVA_DATABASE_URL";

  /** Database role. */
  public static final String USER = "OVA_DATABASE_USER";

  /** File with the password of the role. */
  public static final String PASSWORD_FILE = "OVA_DATABASE_PASSWORD_FILE";

  private DatabaseConfiguration() {}

  /**
   * Builds the settings from the given environment.
   *
   * @param environment environment variables
   * @return the settings
   * @throws ConfigurationException if a setting is missing or the password file is unreadable
   */
  public static DatabaseSettings fromEnvironment(Map<String, String> environment) {
    String url = required(environment, URL);
    if (!url.startsWith("jdbc:postgresql:")) {
      throw new ConfigurationException(URL + " must be a JDBC URL starting with jdbc:postgresql:");
    }
    String user = required(environment, USER);
    String password = SecretFile.read(PASSWORD_FILE, required(environment, PASSWORD_FILE));
    return new DatabaseSettings(url, user, password);
  }

  private static String required(Map<String, String> environment, String name) {
    @Nullable String value = environment.get(name);
    if (value == null || value.isBlank()) {
      throw new ConfigurationException(name + " is not set");
    }
    return value.strip();
  }

  /** Reads secrets from mounted files. */
  static final class SecretFile {

    private SecretFile() {}

    /**
     * Reads a secret file; one trailing line break is ignored.
     *
     * @param setting name of the setting that names the file, for the error message
     * @param path the file
     * @return the content without one trailing line break
     */
    static String read(String setting, String path) {
      String content;
      try {
        content = Files.readString(Path.of(path), StandardCharsets.UTF_8);
      } catch (IOException | InvalidPathException e) {
        throw new ConfigurationException(setting + ": the file " + path + " cannot be read");
      }
      if (content.endsWith("\r\n")) {
        content = content.substring(0, content.length() - 2);
      } else if (content.endsWith("\n")) {
        content = content.substring(0, content.length() - 1);
      }
      if (content.isEmpty()) {
        throw new ConfigurationException(setting + ": the file " + path + " is empty");
      }
      return content;
    }
  }
}
