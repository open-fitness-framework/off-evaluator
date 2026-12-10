package org.openfitnessframework.off.evaluator.server.cli;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Events of {@code ova serve}, {@code ova migrate} and {@code ova pseudonymise} that are not about
 * a request (PROJ-13): invalid settings and start warnings, each naming the setting.
 */
final class CommandEvents {

  private static final Logger LOG = LoggerFactory.getLogger(CommandEvents.class);

  /** A setting's name at the start of a configuration message. */
  private static final Pattern SETTING = Pattern.compile("^([A-Z][A-Z0-9_]*[A-Z0-9])\\b");

  private CommandEvents() {}

  /**
   * {@code config.invalid}: a setting stops the command (exit code {@code 2}).
   *
   * @param command e.g. {@code serve}
   * @param problem the message, which starts with the setting's name
   */
  static void invalid(String command, String problem) {
    LOG.atError()
        .setMessage("config.invalid")
        .addKeyValue("command", command)
        .addKeyValue("setting", setting(problem))
        .addKeyValue("problem", problem)
        .log();
  }

  /**
   * {@code serve.warning}: a setting is not usable, but the OVA starts (e.g. {@code
   * HEALTH_TOKEN_FILE}).
   *
   * @param problem the message, which starts with the setting's name
   */
  static void warning(String problem) {
    LOG.atWarn()
        .setMessage("serve.warning")
        .addKeyValue("setting", setting(problem))
        .addKeyValue("problem", problem)
        .log();
  }

  /**
   * The setting a configuration message names.
   *
   * @param problem the message
   * @return the setting, {@code null} if the message does not start with one
   */
  static @Nullable String setting(String problem) {
    Matcher matcher = SETTING.matcher(problem);
    return matcher.find() ? matcher.group(1) : null;
  }
}
