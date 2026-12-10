package org.openfitnessframework.off.evaluator.server.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.ILoggerFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** {@code OVA_LOG_LEVEL} (PROJ-13, AC-4): the lowest level any command logs. */
public final class LogSettings {

  /** The setting. */
  public static final String LEVEL = "OVA_LOG_LEVEL";

  /** Its values, from the most to the least severe. */
  public static final List<String> LEVELS = List.of("ERROR", "WARN", "INFO", "DEBUG");

  /** What is wrong with a value that is not one of {@link #LEVELS}. */
  public static final String PROBLEM = "must be one of ERROR, WARN, INFO or DEBUG";

  private LogSettings() {}

  /**
   * Reads the level from the environment.
   *
   * @param environment the environment
   * @return the level ({@code INFO} when unset), empty if the value is not one of {@link #LEVELS}
   */
  public static Optional<String> level(Map<String, String> environment) {
    String value = environment.get(LEVEL);
    if (value == null) {
      return Optional.of("INFO");
    }
    return LEVELS.contains(value) ? Optional.of(value) : Optional.empty();
  }

  /**
   * Makes every logger of the OVA log at the level and above; libraries stay at {@code WARN} and
   * above ({@link LibraryFilter}).
   *
   * @param level one of {@link #LEVELS}
   */
  public static void apply(String level) {
    Logger root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
    if (root instanceof ch.qos.logback.classic.Logger logback) {
      logback.setLevel(Level.toLevel(level, Level.INFO));
    }
  }

  /** Writes every line still queued and stops logging; for the end of the process only. */
  public static void flush() {
    ILoggerFactory factory = LoggerFactory.getILoggerFactory();
    if (factory instanceof LoggerContext context) {
      context.stop();
    }
  }
}
