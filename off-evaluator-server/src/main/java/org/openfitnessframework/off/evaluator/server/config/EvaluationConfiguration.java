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
 * Reads the evaluation settings at {@code ova serve} start (PROJ-7, AC-1 to AC-3, AC-22, AC-41,
 * AC-47). A bad value names the setting; a bad definition file is named with off-core's violation
 * code, never with its content.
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

  /** Total of resolved artifacts per evaluation, for the resolver and off-core alike. */
  public static final String MAX_TOTAL_BYTES = "OVA_EVALUATION_MAX_TOTAL_BYTES";

  /** Default of {@code OVA_EVALUATOR_ID}. */
  public static final String DEFAULT_EVALUATOR_ID = "https://open-fitness-framework.org/ova";

  /** Default of {@code OVA_EVALUATION_MAX_BODY_BYTES}: 64 MiB. */
  public static final long DEFAULT_MAX_BODY_BYTES = 64L * 1024 * 1024;

  /** Default of {@code OVA_EVALUATION_MAX_TOTAL_BYTES}: 64 MiB. */
  public static final long DEFAULT_MAX_TOTAL_BYTES = 64L * 1024 * 1024;

  /** Least value of {@code OVA_EVALUATION_MAX_TOTAL_BYTES}: 16 MiB. */
  public static final long MIN_MAX_TOTAL_BYTES = 16L * 1024 * 1024;

  /** Largest value of {@code OVA_EVALUATION_MAX_TOTAL_BYTES}: 256 MiB, off-core's own total. */
  public static final long LARGEST_MAX_TOTAL_BYTES = 256L * 1024 * 1024;

  /** Room for the request in the budget, beyond the total: 16 MiB (off-core's document limit). */
  public static final long REQUEST_ROOM_BYTES = 16L * 1024 * 1024;

  /** Default of {@code OVA_EVALUATION_MEMORY_BYTES}: 80 MiB, the default total plus a request. */
  public static final long DEFAULT_MEMORY_BYTES = DEFAULT_MAX_TOTAL_BYTES + REQUEST_ROOM_BYTES;

  private EvaluationConfiguration() {}

  /**
   * The evaluation settings.
   *
   * @param definitions the supported definitions
   * @param evaluatorId {@code evaluator.id}
   * @param maxBodyBytes most bytes of a body
   * @param memoryBytes the byte budget of the instance
   * @param maxTotalBytes the total of resolved artifacts per evaluation
   */
  public record Settings(
      SupportedSet definitions,
      String evaluatorId,
      long maxBodyBytes,
      long memoryBytes,
      long maxTotalBytes) {}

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
    long memory = number(environment, MEMORY_BYTES, DEFAULT_MEMORY_BYTES);
    long total = number(environment, MAX_TOTAL_BYTES, DEFAULT_MAX_TOTAL_BYTES);
    if (total < MIN_MAX_TOTAL_BYTES || total > LARGEST_MAX_TOTAL_BYTES) {
      throw new ConfigurationException(
          MAX_TOTAL_BYTES
              + " must be from "
              + MIN_MAX_TOTAL_BYTES
              + " (16 MiB) to "
              + LARGEST_MAX_TOTAL_BYTES
              + " (256 MiB)");
    }
    if (memory < total + REQUEST_ROOM_BYTES) {
      throw new ConfigurationException(
          MEMORY_BYTES
              + " must be at least "
              + MAX_TOTAL_BYTES
              + " plus "
              + REQUEST_ROOM_BYTES
              + " (16 MiB), here "
              + (total + REQUEST_ROOM_BYTES));
    }
    if (maxBody > memory) {
      throw new ConfigurationException(MAX_BODY_BYTES + " must not be larger than " + MEMORY_BYTES);
    }
    return new Settings(definitions(environment), evaluatorId, maxBody, memory, total);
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
