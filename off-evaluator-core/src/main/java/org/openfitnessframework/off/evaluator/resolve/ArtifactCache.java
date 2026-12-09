package org.openfitnessframework.off.evaluator.resolve;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.openfitnessframework.off.core.model.Digest;

/**
 * Network artifacts of at most {@link #MAX_ENTRY_BYTES}, by digest, in memory, shared by all
 * organisations (AC-26 to AC-29). The content never exceeds the capacity; the least recently used
 * artifacts are evicted first. Only positive answers enter it. Thread-safe.
 */
final class ArtifactCache {

  /** Largest artifact that is cached: 4 MiB. */
  static final int MAX_ENTRY_BYTES = 4 * 1024 * 1024;

  /** A cached artifact and the source it was fetched from. */
  // the bytes are verified, never changed and only handed on inside this package
  @SuppressWarnings("ArrayRecordComponent")
  record Hit(byte[] bytes, String source) {}

  private final long capacity;
  private final Map<Digest, Hit> entries = new LinkedHashMap<>(16, 0.75f, true);
  private long size;

  ArtifactCache(long capacity) {
    this.capacity = capacity;
  }

  synchronized Optional<Hit> get(Digest digest) {
    return Optional.ofNullable(entries.get(digest));
  }

  /** Keeps verified bytes, unless they are larger than an entry or the whole cache may be. */
  synchronized void put(Digest digest, byte[] bytes, String source) {
    if (bytes.length > MAX_ENTRY_BYTES || bytes.length > capacity) {
      return;
    }
    Hit previous = entries.remove(digest);
    if (previous != null) {
      size -= previous.bytes().length;
    }
    Iterator<Hit> eldest = entries.values().iterator();
    while (size + bytes.length > capacity) {
      size -= eldest.next().bytes().length;
      eldest.remove();
    }
    entries.put(digest, new Hit(bytes, source));
    size += bytes.length;
  }

  synchronized long size() {
    return size;
  }

  synchronized boolean contains(Digest digest) {
    return entries.containsKey(digest);
  }
}
