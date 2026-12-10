package org.openfitnessframework.off.evaluator.conformance;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonLimits;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonPointer;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.resolve.ArtifactResolver;
import org.openfitnessframework.off.core.resolve.LocalDirectoryResolver;
import org.openfitnessframework.off.core.resolve.Resolution;
import org.openfitnessframework.off.core.resolve.VerifiedResolution;

/**
 * A case directory (AC-17, AC-21): {@code inputs} of {@code case.json} and the artifact index
 * ({@code inputs.artifacts}, default {@code artifacts.json}), read through off-core's {@link
 * LocalDirectoryResolver}, which keeps every path inside the case directory. Reads nothing else:
 * never {@code expected}, never a file the index does not list. Every problem is a {@link
 * CaseException}.
 */
final class CaseDirectory {

  /** The case file in the case directory. */
  static final String CASE_FILE = "case.json";

  /** Most bytes read of one indexed file as a supplied file: one more than PROJ-6 uses. */
  static final int SUPPLIED_READ_LIMIT = 16 * 1024 * 1024 + 1;

  private final JsonObject inputs;
  private final LocalDirectoryResolver index;
  private final List<ArtifactRef> entries;
  private final VerifiedResolution verified;

  private CaseDirectory(
      JsonObject inputs, LocalDirectoryResolver index, List<ArtifactRef> entries) {
    this.inputs = inputs;
    this.index = index;
    this.entries = List.copyOf(entries);
    this.verified = VerifiedResolution.of(index);
  }

  /** Reads {@code case.json} and opens the index of an existing case directory. */
  static CaseDirectory open(Path dir) {
    Path file = dir.resolve(CASE_FILE);
    if (!Files.isRegularFile(file)) {
      throw new CaseException(CASE_FILE + " is missing in the case directory");
    }
    if (!confined(dir, file)) {
      throw new CaseException(CASE_FILE + " lies outside the case directory (symbolic link)");
    }
    Validation<JsonValue> json = OffJson.parse(read(file, JsonLimits.DEFAULTS.maxDocumentBytes()));
    if (!json.isValid()) {
      throw CaseException.of(CASE_FILE + " is not strict JSON", json.violations());
    }
    if (!(json.value() instanceof JsonObject object)) {
      throw new CaseException(CASE_FILE + " is not a JSON object");
    }
    JsonValue inputs = object.members().get("inputs");
    if (!(inputs instanceof JsonObject inputObject)) {
      throw new CaseException(
          CASE_FILE
              + (inputs == null ? ": the member inputs is missing" : ": inputs is not an object"));
    }
    Path indexDir = indexDirectory(dir, inputObject);
    Path indexFile = indexDir.resolve(LocalDirectoryResolver.INDEX_FILE);
    if (!Files.isRegularFile(indexFile)) {
      throw new CaseException("the artifact index is missing: " + indexPath(inputObject));
    }
    Validation<LocalDirectoryResolver> resolver = LocalDirectoryResolver.open(indexDir);
    if (!resolver.isValid()) {
      throw CaseException.of(
          "the artifact index " + indexPath(inputObject) + " is invalid", resolver.violations());
    }
    return new CaseDirectory(inputObject, resolver.value(), entries(indexFile));
  }

  /** The references of every index entry, in index order (the index is valid already). */
  private static List<ArtifactRef> entries(Path indexFile) {
    Validation<JsonValue> json =
        OffJson.parse(read(indexFile, JsonLimits.DEFAULTS.maxDocumentBytes()));
    List<ArtifactRef> refs = new ArrayList<>();
    if (json.isValid()
        && json.value() instanceof JsonObject index
        && index.members().get("artifacts") instanceof JsonArray artifacts) {
      for (JsonValue entry : artifacts.elements()) {
        if (entry instanceof JsonObject object) {
          Map<String, JsonValue> members = new LinkedHashMap<>();
          object.get("id").ifPresent(id -> members.put("id", id));
          object.get("digest").ifPresent(digest -> members.put("digest", digest));
          Validation<ArtifactRef> ref = ArtifactRef.read(new JsonObject(members));
          if (ref.isValid()) {
            refs.add(ref.value());
          }
        }
      }
    }
    return refs;
  }

  /** The real path of a file (after symbolic links) lies inside the directory. */
  private static boolean confined(Path dir, Path file) {
    try {
      return file.toRealPath().startsWith(dir.toRealPath());
    } catch (IOException e) {
      throw new CaseException(CASE_FILE + " cannot be read");
    }
  }

  /** Reads at most one byte more than the limit, so an oversized file stays oversized. */
  private static byte[] read(Path file, int limit) {
    try (InputStream in = Files.newInputStream(file)) {
      return in.readNBytes(limit + 1);
    } catch (IOException e) {
      throw new CaseException(file.getFileName() + " cannot be read");
    }
  }

  private static String indexPath(JsonObject inputs) {
    return inputs.members().get("artifacts") instanceof JsonString s
        ? s.value()
        : LocalDirectoryResolver.INDEX_FILE;
  }

  /**
   * The directory of the index: {@code inputs.artifacts} is a confined relative path whose last
   * segment is {@code artifacts.json}, the fixed name of off-core's index.
   */
  private static Path indexDirectory(Path dir, JsonObject inputs) {
    JsonValue value = inputs.members().get("artifacts");
    if (value == null) {
      return dir;
    }
    if (!(value instanceof JsonString s)) {
      throw new CaseException("/inputs/artifacts is not a string");
    }
    String path = s.value();
    String[] segments = path.split("/", -1);
    boolean confined = !path.contains("\\") && !path.contains(":");
    for (String segment : segments) {
      confined &= !segment.isEmpty() && !segment.equals(".") && !segment.equals("..");
    }
    if (!confined || !segments[segments.length - 1].equals(LocalDirectoryResolver.INDEX_FILE)) {
      throw new CaseException(
          "/inputs/artifacts must be a relative path to a file named "
              + LocalDirectoryResolver.INDEX_FILE);
    }
    Path result = dir;
    for (int i = 0; i < segments.length - 1; i++) {
      result = result.resolve(segments[i]);
    }
    return result;
  }

  /**
   * The bytes of every indexed file that can be read, as supplied files (AC-18): matched later by
   * the digest the OVA computes, so a file whose bytes do not match its entry is simply not used.
   */
  List<byte[]> suppliedFiles() {
    List<byte[]> files = new ArrayList<>();
    for (ArtifactRef ref : entries) {
      ArtifactResolver.Lookup lookup = index.lookup(ref);
      if (lookup instanceof ArtifactResolver.Found found) {
        try (InputStream in = found.stream()) {
          files.add(in.readNBytes(SUPPLIED_READ_LIMIT));
        } catch (IOException e) {
          // an unreadable file is not supplied; a pinned artifact it held is missing
        }
      }
    }
    return files;
  }

  /** A required {@code ArtifactRef} member of {@code inputs}. */
  ArtifactRef ref(String name) {
    JsonValue value = inputs.members().get(name);
    if (value == null) {
      throw new CaseException("the member " + pointer(name) + " is missing");
    }
    return ref(value, pointer(name));
  }

  /** An optional array of {@code ArtifactRef}s, or {@code null} if absent. */
  @Nullable List<ArtifactRef> refs(String name) {
    JsonValue value = inputs.members().get(name);
    if (value == null) {
      return null;
    }
    if (!(value instanceof JsonArray array)) {
      throw new CaseException(pointer(name) + " is not an array");
    }
    List<ArtifactRef> refs = new ArrayList<>();
    for (int i = 0; i < array.elements().size(); i++) {
      refs.add(ref(array.elements().get(i), JsonPointer.append(pointer(name), i)));
    }
    return refs;
  }

  /** The verified bytes of an input: it must be in the index and match its digest (AC-21). */
  byte[] bytes(ArtifactRef ref, String pointer) {
    Resolution resolution = verified.resolve(ref);
    if (resolution instanceof Resolution.Verified found) {
      return found.bytes();
    }
    String why =
        switch (resolution) {
          case Resolution.NotFound n -> "is not in the case's artifact index or cannot be read";
          case Resolution.DigestMismatch m -> "does not match the digest of its index entry";
          default -> "cannot be used (" + resolution.getClass().getSimpleName() + ")";
        };
    throw new CaseException(pointer + " " + ref.id() + " " + why);
  }

  /** The verified bytes of an indexed artifact, or {@code null} if it is missing or mismatches. */
  byte @Nullable [] bytesIfPresent(ArtifactRef ref) {
    return verified.resolve(ref) instanceof Resolution.Verified found ? found.bytes() : null;
  }

  static String pointer(String name) {
    return JsonPointer.append("/inputs", name);
  }

  private static ArtifactRef ref(JsonValue value, String pointer) {
    Validation<ArtifactRef> ref = ArtifactRef.read(value);
    if (!ref.isValid()) {
      throw CaseException.of(pointer + " is not an ArtifactRef", ref.violations());
    }
    return ref.value();
  }
}
