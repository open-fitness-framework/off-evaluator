package org.openfitnessframework.off.evaluator.definition;

import java.util.List;
import java.util.Objects;
import org.openfitnessframework.off.core.definition.SupportedDefinition;
import org.openfitnessframework.off.core.definition.SupportedDefinitions;
import org.openfitnessframework.off.core.model.ArtifactRef;

/**
 * The definitions this OVA supports, read once at start (AC-1 to AC-5). Immutable and thread-safe.
 */
public final class SupportedSet {

  /**
   * One supported definition.
   *
   * @param ref its {@code id} and digest
   * @param support {@link Support#PLUGIN} or {@link Support#GENERIC_ONLY}
   */
  public record Listed(ArtifactRef ref, Support support) {
    /** Checks that nothing is missing. */
    public Listed {
      Objects.requireNonNull(ref, "ref");
      Objects.requireNonNull(support, "support");
    }
  }

  private final SupportedDefinitions definitions;

  /**
   * Wraps off-core's set.
   *
   * @param definitions the supported definitions
   */
  public SupportedSet(SupportedDefinitions definitions) {
    this.definitions = Objects.requireNonNull(definitions, "definitions");
  }

  /**
   * No supported definition (AC-3).
   *
   * @return the empty set
   */
  public static SupportedSet empty() {
    return new SupportedSet(SupportedDefinitions.build(List.of()).value());
  }

  /**
   * off-core's set, for the evaluator.
   *
   * @return the supported definitions
   */
  public SupportedDefinitions definitions() {
    return definitions;
  }

  /**
   * How a definition is supported.
   *
   * @param ref the definition's {@code id} and digest
   * @return plug-in, generic only or unsupported
   */
  public Support support(ArtifactRef ref) {
    return definitions.find(ref).map(SupportedSet::support).orElse(Support.UNSUPPORTED);
  }

  /**
   * The supported definitions, sorted by {@code id}, then digest value (AC-8).
   *
   * @return the list
   */
  public List<Listed> listed() {
    return definitions.supported().stream().map(d -> new Listed(d.ref(), support(d))).toList();
  }

  /**
   * How many definitions use the built-in plug-in.
   *
   * @return the count
   */
  public long pluginCount() {
    return definitions.supported().stream().filter(d -> !d.isGenericOnly()).count();
  }

  /**
   * How many definitions are supported.
   *
   * @return the count
   */
  public int size() {
    return definitions.supported().size();
  }

  private static Support support(SupportedDefinition definition) {
    return definition.isGenericOnly() ? Support.GENERIC_ONLY : Support.PLUGIN;
  }
}
