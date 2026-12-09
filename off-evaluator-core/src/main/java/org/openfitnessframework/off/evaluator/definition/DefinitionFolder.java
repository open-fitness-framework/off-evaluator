package org.openfitnessframework.off.evaluator.definition;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.Violation;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.definition.DefinitionEntry;
import org.openfitnessframework.off.core.definition.SupportedDefinitions;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionDefinition;

/**
 * Reads the supported definitions from a folder (AC-1, AC-2, AC-5): every regular file directly in
 * it whose name ends in {@code .json} and does not start with {@code .} (symbolic links followed),
 * one {@code AssertionDefinition} each; its reference is the document's {@code id} and the SHA-256
 * of the file's bytes. The §7.3 example definition at its exact digest gets the built-in plug-in,
 * every other definition is "generic only".
 */
public final class DefinitionFolder {

  /** Largest definition file: 16 MiB. */
  public static final long MAX_FILE_BYTES = 16L * 1024 * 1024;

  private DefinitionFolder() {}

  /**
   * Reads the folder.
   *
   * @param folder the folder
   * @return the supported definitions, in file name order
   * @throws DefinitionFolderException if the folder or a file cannot be used
   */
  public static SupportedSet read(Path folder) throws DefinitionFolderException {
    if (!Files.isDirectory(folder)) {
      throw new DefinitionFolderException("the folder does not exist or is not a folder");
    }
    List<Path> files = new ArrayList<>();
    try (DirectoryStream<Path> entries = Files.newDirectoryStream(folder)) {
      for (Path entry : entries) {
        String name = entry.getFileName().toString();
        if (name.endsWith(".json") && !name.startsWith(".") && !Files.isDirectory(entry)) {
          files.add(entry);
        }
      }
    } catch (IOException | SecurityException e) {
      throw new DefinitionFolderException("the folder cannot be read");
    }
    files.sort((a, b) -> a.getFileName().toString().compareTo(b.getFileName().toString()));

    List<DefinitionEntry> entries = new ArrayList<>();
    for (Path file : files) {
      entries.add(entry(file));
    }
    Validation<SupportedDefinitions> built = SupportedDefinitions.build(entries);
    if (!built.isValid()) {
      Violation first = built.violations().getFirst();
      throw new DefinitionFolderException(
          name(files, first.pointer()) + ": " + first.code().name());
    }
    return new SupportedSet(built.value());
  }

  private static DefinitionEntry entry(Path file) throws DefinitionFolderException {
    String name = file.getFileName().toString();
    byte[] bytes;
    try {
      if (!Files.isRegularFile(file)) {
        throw new DefinitionFolderException(name + ": not a regular file");
      }
      if (Files.size(file) > MAX_FILE_BYTES) {
        throw new DefinitionFolderException(name + ": larger than 16 MiB");
      }
      bytes = Files.readAllBytes(file);
    } catch (IOException | SecurityException e) {
      throw new DefinitionFolderException(name + ": cannot be read");
    }
    if (bytes.length > MAX_FILE_BYTES) {
      throw new DefinitionFolderException(name + ": larger than 16 MiB");
    }
    Validation<AssertionDefinition> parsed = AssertionDefinition.read(bytes);
    if (!parsed.isValid()) {
      throw new DefinitionFolderException(
          name + ": " + parsed.violations().getFirst().code().name());
    }
    ArtifactRef ref = new ArtifactRef(parsed.value().id(), Digests.sha256(bytes));
    return ref.equals(AttributeCompletenessPlugin.DEFINITION)
        ? DefinitionEntry.withPlugin(ref, bytes, new AttributeCompletenessPlugin())
        : DefinitionEntry.genericOnly(ref, bytes);
  }

  /** The file of the entry a violation points at ({@code /<index>…}). */
  private static String name(List<Path> files, String pointer) {
    String[] parts = pointer.split("/", 3);
    if (parts.length >= 2) {
      try {
        int index = Integer.parseInt(parts[1]);
        if (index >= 0 && index < files.size()) {
          return files.get(index).getFileName().toString();
        }
      } catch (NumberFormatException e) {
        // falls through
      }
    }
    return "a definition file";
  }
}
