package org.openfitnessframework.off.evaluator.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.Digest;

/** AC-26 to AC-28: the bounded cache by digest. */
class ArtifactCacheTest {

  private static Digest digest(byte[] bytes) {
    return Digests.sha256(bytes);
  }

  @Test
  void evictsTheLeastRecentlyUsedFirstAndNeverExceedsItsCapacity() {
    ArtifactCache cache = new ArtifactCache(30);
    byte[] a = new byte[10];
    byte[] b = new byte[10];
    b[0] = 1;
    byte[] c = new byte[10];
    c[0] = 2;
    byte[] d = new byte[15];
    cache.put(digest(a), a, "ofc");
    cache.put(digest(b), b, "mirror-1");
    cache.put(digest(c), c, "id-location");
    assertThat(cache.size()).isEqualTo(30);
    // a is used again, so b is now the least recently used
    assertThat(cache.get(digest(a))).get().extracting(ArtifactCache.Hit::source).isEqualTo("ofc");
    cache.put(digest(d), d, "ofc");
    assertThat(cache.size()).isLessThanOrEqualTo(30);
    assertThat(cache.contains(digest(b))).isFalse();
    assertThat(cache.contains(digest(c))).isFalse();
    assertThat(cache.contains(digest(a))).isTrue();
    assertThat(cache.contains(digest(d))).isTrue();
  }

  @Test
  void keepsNothingLargerThanAnEntryOrTheWholeCache() {
    ArtifactCache small = new ArtifactCache(5);
    byte[] six = new byte[6];
    small.put(digest(six), six, "ofc");
    assertThat(small.size()).isZero();

    ArtifactCache cache = new ArtifactCache(ResolverSettings.DEFAULT_CACHE_BYTES);
    byte[] large = new byte[ArtifactCache.MAX_ENTRY_BYTES + 1];
    cache.put(digest(large), large, "ofc");
    assertThat(cache.contains(digest(large))).isFalse();
    byte[] limit = new byte[ArtifactCache.MAX_ENTRY_BYTES];
    cache.put(digest(limit), limit, "ofc");
    assertThat(cache.contains(digest(limit))).isTrue();
  }

  @Test
  void storingTheSameDigestAgainReplacesIt() {
    ArtifactCache cache = new ArtifactCache(100);
    byte[] a = new byte[10];
    cache.put(digest(a), a, "ofc");
    cache.put(digest(a), a, "mirror-1");
    assertThat(cache.size()).isEqualTo(10);
    assertThat(cache.get(digest(a)))
        .get()
        .extracting(ArtifactCache.Hit::source)
        .isEqualTo("mirror-1");
  }
}
