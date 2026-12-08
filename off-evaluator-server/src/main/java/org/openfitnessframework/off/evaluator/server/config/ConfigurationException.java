package org.openfitnessframework.off.evaluator.server.config;

import java.io.Serial;

/** A setting is missing or unusable; the message names the setting, never a secret value. */
public final class ConfigurationException extends RuntimeException {

  @Serial private static final long serialVersionUID = 1L;

  /**
   * Creates the exception.
   *
   * @param message what is wrong and which setting to fix
   */
  public ConfigurationException(String message) {
    super(message);
  }
}
