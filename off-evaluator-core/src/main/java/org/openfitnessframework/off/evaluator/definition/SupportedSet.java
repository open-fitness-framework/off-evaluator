package org.openfitnessframework.off.evaluator.definition;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.definition.DefinitionEntry;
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
   * Builds a set from given definitions (PROJ-9, a conformance case's {@code
   * supportedDefinitions}): the §7.3 definition at its exact digest gets the built-in plug-in,
   * every other definition is "generic only", as in a definitions folder.
   *
   * @param refs the definitions' references
   * @param bytes their bytes, in the same order
   * @return the set, or off-core's violations (pointers {@code /<index>…})
   */
  public static Validation<SupportedSet> of(List<ArtifactRef> refs, List<byte[]> bytes) {
    if (refs.size() != bytes.size()) {
      throw new IllegalArgumentException("one byte array per reference");
    }
    List<DefinitionEntry> entries = new ArrayList<>();
    for (int i = 0; i < refs.size(); i++) {
      ArtifactRef ref = refs.get(i);
      entries.add(
          ref.equals(AttributeCompletenessPlugin.DEFINITION)
              ? DefinitionEntry.withPlugin(ref, bytes.get(i), new AttributeCompletenessPlugin())
              : DefinitionEntry.genericOnly(ref, bytes.get(i)));
    }
    Validation<SupportedDefinitions> built = SupportedDefinitions.build(entries);
    return built.isValid()
        ? Validation.valid(new SupportedSet(built.value()))
        : Validation.invalid(built.violations());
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
