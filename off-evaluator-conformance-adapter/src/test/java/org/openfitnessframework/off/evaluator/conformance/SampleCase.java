package org.openfitnessframework.off.evaluator.conformance;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.ArtifactRef;

/**
 * A conformance case in off-conformance's case format, written at test time into a directory:
 * {@code case.json} with {@code inputs} (and an {@code expected} the adapter must never read), the
 * artifact index and the indexed files. Reports are signed at test time by {@link Appendix}.
 */
final class SampleCase {

  static final String DEFINITIONS = "definitions/";

  private final Appendix appendix;
  private final Map<String, Entry> files = new LinkedHashMap<>();
  private @Nullable ArtifactRef request;
  private @Nullable List<ArtifactRef> authorized;
  private @Nullable List<ArtifactRef> definitions;
  private String indexPath = "artifacts.json";

  @SuppressWarnings("ArrayRecordComponent") // test data, never compared
  private record Entry(ArtifactRef ref, byte[] bytes) {}

  SampleCase(Appendix appendix) {
    this.appendix = appendix;
  }

  /** The Appendix A profile, policy and definitions, all indexed, both definitions supported. */
  static SampleCase appendixA(Appendix appendix) {
    SampleCase c = new SampleCase(appendix);
    c.file("profile.json", appendix.profileRef(), appendix.profile);
    c.file("trust-policy.json", appendix.policyRef(), appendix.policy);
    ArtifactRef completeness = completeness(appendix);
    ArtifactRef conformity =
        Appendix.ref("https://defs.example.org/off/schema-conformity/1.0", appendix.conformity);
    c.file(DEFINITIONS + "attribute-completeness-1.0.json", completeness, appendix.completeness);
    c.file(DEFINITIONS + "schema-conformity-1.0.json", conformity, appendix.conformity);
    c.definitions = List.of(completeness, conformity);
    c.authorized = List.of(appendix.policyRef());
    return c;
  }

  static ArtifactRef completeness(Appendix appendix) {
    return Appendix.ref(
        "https://defs.example.org/off/attribute-completeness/1.0", appendix.completeness);
  }

  /** Adds an indexed file. */
  SampleCase file(String path, ArtifactRef ref, byte[] bytes) {
    files.put(path, new Entry(ref, bytes));
    return this;
  }

  /** Adds a report signed at test time and returns its reference. */
  ArtifactRef report(String path, byte[] jws) {
    ArtifactRef ref = Appendix.ref("https://validator.example/reports/" + path, jws);
    file("reports/" + path, ref, jws);
    return ref;
  }

  /** The request, indexed as request.json and named by {@code inputs.request}. */
  SampleCase request(byte[] bytes) {
    request = Appendix.ref("https://evaluator.example/requests/case.json", bytes);
    return file("request.json", request, bytes);
  }

  SampleCase authorized(@Nullable List<ArtifactRef> refs) {
    authorized = refs;
    return this;
  }

  SampleCase definitions(@Nullable List<ArtifactRef> refs) {
    definitions = refs;
    return this;
  }

  SampleCase indexPath(String path) {
    indexPath = path;
    return this;
  }

  /** Writes the case into {@code dir} and returns it. */
  Path write(Path dir) {
    try {
      Files.createDirectories(dir);
      Path indexDir = dir;
      String[] segments = indexPath.split("/", -1);
      for (int i = 0; i < segments.length - 1; i++) {
        indexDir = indexDir.resolve(segments[i]);
      }
      Files.createDirectories(indexDir);
      List<String> entries = new ArrayList<>();
      for (Map.Entry<String, Entry> file : files.entrySet()) {
        Path target = indexDir.resolve(file.getKey());
        Files.createDirectories(target.getParent());
        Files.write(target, file.getValue().bytes());
        entries.add(
            "{\"id\":\""
                + file.getValue().ref().id()
                + "\",\"digest\":"
                + digest(file.getValue().ref())
                + ",\"path\":\""
                + file.getKey()
                + "\"}");
      }
      Files.writeString(
          indexDir.resolve("artifacts.json"),
          "{\"artifacts\":[" + String.join(",", entries) + "]}",
          StandardCharsets.UTF_8);
      StringBuilder inputs = new StringBuilder("{");
      List<String> members = new ArrayList<>();
      if (request != null) {
        members.add("\"request\":" + ref(request));
      }
      if (authorized != null) {
        members.add("\"authorizedTrustPolicies\":" + refs(authorized));
      }
      if (definitions != null) {
        members.add("\"supportedDefinitions\":" + refs(definitions));
      }
      if (!indexPath.equals("artifacts.json")) {
        members.add("\"artifacts\":\"" + indexPath + "\"");
      }
      inputs.append(String.join(",", members)).append('}');
      Files.writeString(
          dir.resolve("case.json"),
          "{\"id\":\"sample-001\",\"class\":\"core-evaluator\",\"inputs\":"
              + inputs
              + ",\"expected\":{\"this is\":\"never read\""
              + "}}",
          StandardCharsets.UTF_8);
      return dir;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  Appendix appendix() {
    return appendix;
  }

  static String ref(ArtifactRef ref) {
    return "{\"id\":\"" + ref.id() + "\",\"digest\":" + digest(ref) + "}";
  }

  private static String refs(List<ArtifactRef> refs) {
    return "[" + String.join(",", refs.stream().map(SampleCase::ref).toList()) + "]";
  }

  private static String digest(ArtifactRef ref) {
    return "{\"algorithm\":\"sha-256\",\"value\":\"" + ref.digest().value() + "\"}";
  }
}
