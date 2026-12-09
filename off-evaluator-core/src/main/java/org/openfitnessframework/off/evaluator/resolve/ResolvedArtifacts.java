package org.openfitnessframework.off.evaluator.resolve;

import java.io.ByteArrayInputStream;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.resolve.ArtifactResolver;
import org.openfitnessframework.off.core.resolve.InMemoryResolver;

/**
 * The verified bytes of every resolved artifact. off-core reads them through {@link #resolver()},
 * which has no network access (AC-30).
 */
public final class ResolvedArtifacts {

  private final Map<ArtifactRef, byte[]> bytes;

  ResolvedArtifacts(Map<ArtifactRef, byte[]> bytes) {
    this.bytes = new LinkedHashMap<>(bytes);
  }

  /**
   * The verified bytes of an artifact.
   *
   * @param ref the pinned artifact
   * @return a copy of its bytes; empty if it is missing
   */
  public Optional<byte[]> bytes(ArtifactRef ref) {
    return Optional.ofNullable(bytes.get(ref)).map(byte[]::clone);
  }

  /**
   * The number of distinct resolved artifacts.
   *
   * @return the count
   */
  public int count() {
    return bytes.size();
  }

  /**
   * The total size of the distinct resolved artifacts.
   *
   * @return bytes
   */
  public long totalBytes() {
    long total = 0;
    for (byte[] b : bytes.values()) {
      total += b.length;
    }
    return total;
  }

  /**
   * A resolver for off-core over the verified bytes and one more artifact (the request), without
   * copying them; it never fetches. off-core checks the digest of what it reads.
   *
   * @param request the pinned request
   * @param requestBytes its bytes
   * @return the resolver
   */
  public ArtifactResolver resolverWith(ArtifactRef request, byte[] requestBytes) {
    Map<ArtifactRef, byte[]> all = new HashMap<>(bytes);
    all.putIfAbsent(request, requestBytes);
    return ref -> {
      byte[] found = all.get(ref);
      return found == null
          ? ArtifactResolver.Lookup.missing("not resolved: " + ref.id())
          : ArtifactResolver.Lookup.found(new ByteArrayInputStream(found));
    };
  }

  /**
   * A resolver for off-core over the verified bytes only; it never fetches.
   *
   * @return the resolver
   */
  public ArtifactResolver resolver() {
    InMemoryResolver.Builder builder = InMemoryResolver.builder();
    bytes.forEach((ref, b) -> builder.add(ref.id(), b));
    return builder.build();
  }
}
