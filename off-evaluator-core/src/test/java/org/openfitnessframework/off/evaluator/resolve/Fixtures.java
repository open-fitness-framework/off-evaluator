package org.openfitnessframework.off.evaluator.resolve;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.evaluator.fetch.FetchLocation;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;
import org.openfitnessframework.off.evaluator.fetch.HostResolver;

/** Artifacts, refs, settings and a clock for resolver tests. */
final class Fixtures {

  static final List<String> HOSTS = List.of("ofc.test", "mirror1.test", "mirror2.test", "ids.test");

  static final FetchRules RULES = FetchRules.of(HOSTS, List.of());

  /** Every name points at 127.0.0.1. */
  static final HostResolver LOOPBACK = host -> List.of(InetAddress.getLoopbackAddress());

  private Fixtures() {}

  static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  static String hex(byte[] bytes) {
    return Digests.sha256(bytes).value();
  }

  static ArtifactRef ref(String id, byte[] bytes) {
    return new ArtifactRef(id, Digests.sha256(bytes));
  }

  static FetchLocation base(String url) {
    return FetchLocation.base(url, RULES);
  }

  static ResolverSettings settings(
      @Nullable String ofc, List<String> mirrors, List<String> idPrefixes) {
    return new ResolverSettings(
        ofc == null ? null : base(ofc),
        mirrors.stream().map(Fixtures::base).toList(),
        idPrefixes.stream().map(Fixtures::base).toList(),
        Duration.ofSeconds(10),
        ResolverSettings.DEFAULT_PARALLELISM,
        Duration.ofMinutes(2),
        ResolverSettings.DEFAULT_CACHE_BYTES);
  }

  /** A clock tests move by hand. */
  static final class MutableClock extends Clock {
    private volatile Instant now;

    MutableClock(Instant now) {
      this.now = now;
    }

    void advance(Duration duration) {
      now = now.plus(duration);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}
