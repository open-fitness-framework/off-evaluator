package org.openfitnessframework.off.evaluator.server.config;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.value.Uris;
import org.openfitnessframework.off.evaluator.definition.DefinitionFolder;
import org.openfitnessframework.off.evaluator.definition.DefinitionFolderException;
import org.openfitnessframework.off.evaluator.definition.SupportedSet;

/**
 * Reads the evaluation settings at {@code ova serve} start (PROJ-7, AC-1 to AC-3, AC-22, AC-41). A
 * bad value names the setting; a bad definition file is named with off-core's violation code, never
 * with its content.
 */
public final class EvaluationConfiguration {

  /** Folder of the supported definition documents. */
  public static final String DEFINITIONS_DIR = "OVA_DEFINITIONS_DIR";

  /** {@code evaluator.id} of every decision, an absolute URI. */
  public static final String EVALUATOR_ID = "OVA_EVALUATOR_ID";

  /** Most bytes of an evaluation body. */
  public static final String MAX_BODY_BYTES = "OVA_EVALUATION_MAX_BODY_BYTES";

  /** Most bytes all running evaluations of the instance hold. */
  public static final String MEMORY_BYTES = "OVA_EVALUATION_MEMORY_BYTES";

  /** Default of {@code OVA_EVALUATOR_ID}. */
  public static final String DEFAULT_EVALUATOR_ID = "https://open-fitness-framework.org/ova";

  /** Default of {@code OVA_EVALUATION_MAX_BODY_BYTES}: 64 MiB. */
  public static final long DEFAULT_MAX_BODY_BYTES = 64L * 1024 * 1024;

  /** Default and least value of {@code OVA_EVALUATION_MEMORY_BYTES}: 272 MiB. */
  public static final long MIN_MEMORY_BYTES = 272L * 1024 * 1024;

  private EvaluationConfiguration() {}

  /**
   * The evaluation settings.
   *
   * @param definitions the supported definitions
   * @param evaluatorId {@code evaluator.id}
   * @param maxBodyBytes most bytes of a body
   * @param memoryBytes the byte budget of the instance
   */
  public record Settings(
      SupportedSet definitions, String evaluatorId, long maxBodyBytes, long memoryBytes) {}

  /**
   * Builds the settings from the given environment.
   *
   * @param environment environment variables
   * @return the settings
   * @throws ConfigurationException if a value is unusable
   */
  public static Settings fromEnvironment(Map<String, String> environment) {
    String evaluatorId = value(environment, EVALUATOR_ID);
    if (evaluatorId == null) {
      evaluatorId = DEFAULT_EVALUATOR_ID;
    } else if (!Uris.isAbsolute(evaluatorId)) {
      throw new ConfigurationException(EVALUATOR_ID + " must be an absolute URI");
    }
    long maxBody = number(environment, MAX_BODY_BYTES, DEFAULT_MAX_BODY_BYTES);
    long memory = number(environment, MEMORY_BYTES, MIN_MEMORY_BYTES);
    if (memory < MIN_MEMORY_BYTES) {
      throw new ConfigurationException(
          MEMORY_BYTES + " must be at least " + MIN_MEMORY_BYTES + " (272 MiB)");
    }
    if (maxBody > memory) {
      throw new ConfigurationException(MAX_BODY_BYTES + " must not be larger than " + MEMORY_BYTES);
    }
    return new Settings(definitions(environment), evaluatorId, maxBody, memory);
  }

  private static SupportedSet definitions(Map<String, String> environment) {
    String folder = value(environment, DEFINITIONS_DIR);
    if (folder == null) {
      return SupportedSet.empty();
    }
    try {
      return DefinitionFolder.read(Path.of(folder));
    } catch (InvalidPathException e) {
      throw new ConfigurationException(DEFINITIONS_DIR + ": not a usable path");
    } catch (DefinitionFolderException e) {
      throw new ConfigurationException(DEFINITIONS_DIR + ": " + e.getMessage());
    }
  }

  private static long number(Map<String, String> environment, String name, long fallback) {
    String value = value(environment, name);
    if (value == null) {
      return fallback;
    }
    if (value.length() > 18 || !value.chars().allMatch(c -> c >= '0' && c <= '9')) {
      throw new ConfigurationException(name + " must be a whole number greater than zero");
    }
    long number = Long.parseLong(value);
    if (number <= 0) {
      throw new ConfigurationException(name + " must be a whole number greater than zero");
    }
    return number;
  }

  private static @Nullable String value(Map<String, String> environment, String name) {
    @Nullable String value = environment.get(name);
    return value == null || value.isBlank() ? null : value.strip();
  }
}
