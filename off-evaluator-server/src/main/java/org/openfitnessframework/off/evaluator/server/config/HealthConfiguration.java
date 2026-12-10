package org.openfitnessframework.off.evaluator.server.config;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/**
 * Reads the settings of {@code /health} (PROJ-3): the token from the file named by {@code
 * HEALTH_TOKEN_FILE} (one trailing line break ignored), never from an environment variable, and the
 * image's version and commit ({@code OVA_VERSION} and {@code OVA_COMMIT}, which the Dockerfile sets
 * from the build arguments {@code APP_VERSION} and {@code GIT_COMMIT}).
 */
public final class HealthConfiguration {

  /** File with the health token. */
  public static final String TOKEN_FILE = "HEALTH_TOKEN_FILE";

  /** Refused: the token must come from a file. */
  public static final String TOKEN = "HEALTH_TOKEN";

  /** The image's {@code APP_VERSION}. */
  public static final String VERSION = "OVA_VERSION";

  /** The image's {@code GIT_COMMIT}. */
  public static final String COMMIT = "OVA_COMMIT";

  /** Version and commit outside the image. */
  public static final String UNKNOWN = "unknown";

  private HealthConfiguration() {}

  /**
   * Builds the settings from the given environment. A missing, unreadable or empty token file is no
   * error (EC-2): {@code warnings} gets a message and {@code /health} answers 401.
   *
   * @param environment environment variables
   * @param warnings receives a message for a token file that cannot be used
   * @return the settings
   * @throws ConfigurationException if {@code HEALTH_TOKEN} is set (AC-11)
   */
  public static HealthSettings fromEnvironment(
      Map<String, String> environment, Consumer<String> warnings) {
    if (environment.containsKey(TOKEN)) {
      // never the value
      throw new ConfigurationException(
          TOKEN
              + " is not supported: put the token into a file and set "
              + TOKEN_FILE
              + " to its path");
    }
    byte[] token = new byte[0];
    @Nullable String file = environment.get(TOKEN_FILE);
    if (file == null || file.isBlank()) {
      warnings.accept(TOKEN_FILE + " is not set; /health answers 401");
    } else {
      try {
        token =
            DatabaseConfiguration.SecretFile.read(TOKEN_FILE, file.strip())
                .getBytes(StandardCharsets.UTF_8);
      } catch (ConfigurationException e) {
        warnings.accept(e.getMessage() + "; /health answers 401");
      }
    }
    return new HealthSettings(token, value(environment, VERSION), value(environment, COMMIT));
  }

  /**
   * The OVA's version, {@code OVA_VERSION} (set in the image), else {@code unknown}.
   *
   * @param environment environment variables
   * @return the version
   */
  public static String version(Map<String, String> environment) {
    return value(environment, VERSION);
  }

  private static String value(Map<String, String> environment, String name) {
    @Nullable String value = environment.get(name);
    return value == null || value.isBlank() ? UNKNOWN : value.strip();
  }
}
