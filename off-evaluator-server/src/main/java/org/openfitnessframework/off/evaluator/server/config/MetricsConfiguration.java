package org.openfitnessframework.off.evaluator.server.config;

import java.util.Map;
import java.util.OptionalInt;
import java.util.regex.Pattern;

/**
 * {@code OVA_METRICS_ENABLED} and {@code OVA_METRICS_PORT} (PROJ-13, AC-16): metrics are off by
 * default; when on, they are served on the management port, never on the API port.
 */
public final class MetricsConfiguration {

  /** {@code true} or {@code false} (the default). */
  public static final String ENABLED = "OVA_METRICS_ENABLED";

  /** The management port, a whole number from 1 to 65535 (default 9464). */
  public static final String PORT = "OVA_METRICS_PORT";

  /** The default management port. */
  public static final int DEFAULT_PORT = 9464;

  private static final Pattern NUMBER = Pattern.compile("[0-9]{1,5}");

  private MetricsConfiguration() {}

  /**
   * Reads the settings.
   *
   * @param environment the environment
   * @param apiPort the API port, which the management port must differ from
   * @return the management port, empty when metrics are off
   * @throws ConfigurationException naming the setting that is wrong
   */
  public static OptionalInt fromEnvironment(Map<String, String> environment, int apiPort) {
    String enabled = environment.get(ENABLED);
    if (enabled == null || enabled.equals("false")) {
      return OptionalInt.empty();
    }
    if (!enabled.equals("true")) {
      throw new ConfigurationException(ENABLED + " must be true or false");
    }
    String value = environment.get(PORT);
    int port = DEFAULT_PORT;
    if (value != null) {
      if (!NUMBER.matcher(value).matches()
          || Integer.parseInt(value) < 1
          || Integer.parseInt(value) > 65535) {
        throw new ConfigurationException(PORT + " must be a whole number from 1 to 65535");
      }
      port = Integer.parseInt(value);
    }
    if (port == apiPort) {
      throw new ConfigurationException(PORT + " must differ from the API port " + apiPort);
    }
    return OptionalInt.of(port);
  }
}
