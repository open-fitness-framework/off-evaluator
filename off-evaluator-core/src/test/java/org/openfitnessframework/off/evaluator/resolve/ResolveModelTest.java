package org.openfitnessframework.off.evaluator.resolve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** AC-11 and the record's values. */
class ResolveModelTest {

  private static Answer.Deleted deleted(String json) {
    return Resolver.deleted(json.getBytes(StandardCharsets.UTF_8));
  }

  @Test
  void readsWellFormedDeletionDetails() {
    assertThat(
            deleted("{\"deletedAt\":\"2026-11-01T10:00:00.5+01:00\",\"reason\":\"court order\"}"))
        .isEqualTo(new Answer.Deleted("2026-11-01T10:00:00.5+01:00", "court order"));
    assertThat(deleted("{\"deletedAt\":\"2026-11-01t10:00:00z\",\"reason\":\"x\"}"))
        .isEqualTo(new Answer.Deleted("2026-11-01t10:00:00z", "x"));
  }

  @Test
  void dropsMissingOrMalformedDeletionDetails() {
    Answer.Deleted none = new Answer.Deleted(null, null);
    for (String body :
        List.of(
            "",
            "not json",
            "[]",
            "{}",
            "{\"deletedAt\":\"2026-11-01T10:00:00Z\"}",
            "{\"reason\":\"legal\"}",
            "{\"deletedAt\":\"2026-11-01\",\"reason\":\"legal\"}",
            "{\"deletedAt\":\"2026-13-01T10:00:00Z\",\"reason\":\"legal\"}",
            "{\"deletedAt\":\"2026-11-01T10:00:00Z\",\"reason\":\"\"}",
            "{\"deletedAt\":\"2026-11-01T10:00:00Z\",\"reason\":\"" + "x".repeat(65) + "\"}",
            "{\"deletedAt\":\"2026-11-01T10:00:00Z\",\"reason\":\"a\\u0007b\"}",
            "{\"deletedAt\":\"2026-11-01T10:00:00Z\",\"reason\":7}")) {
      assertThat(deleted(body)).as(body).isEqualTo(none);
    }
  }

  @Test
  void reasonsCountCharactersNotBytes() {
    assertThat(Resolver.isReason("ä".repeat(64))).isTrue();
    assertThat(Resolver.isReason("͸")).isFalse();
    assertThat(Resolver.isReason("\ud800")).isFalse();
  }

  @Test
  void answersHaveTheirNames() {
    assertThat(new Answer.NotFound().name()).isEqualTo("not-found");
    assertThat(new Answer.Deleted(null, null).name()).isEqualTo("deleted");
    assertThat(new Answer.OtherBytes().name()).isEqualTo("other-bytes");
    assertThat(new Answer.TooLarge().name()).isEqualTo("too-large");
    assertThat(new Answer.Unavailable("timeout").name()).isEqualTo("unavailable");
    assertThatThrownBy(() -> new Answer.Deleted("2026-11-01T10:00:00Z", null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new Answer.Deleted(null, "x"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(Role.PROFILE.specName()).isEqualTo("profile");
    assertThat(Role.TRUST_POLICY.specName()).isEqualTo("trustPolicy");
    assertThat(Role.REPORT.specName()).isEqualTo("report");
  }

  @Test
  void settingsCheckTheirValues() {
    ResolverSettings offline = ResolverSettings.offline();
    assertThat(offline.hasNetworkSources()).isFalse();
    assertThat(offline.fetchTimeout()).isEqualTo(Duration.ofSeconds(30));
    assertThat(offline.parallelism()).isEqualTo(64);
    assertThat(offline.deadline()).isEqualTo(Duration.ofMinutes(2));
    assertThat(offline.cacheBytes()).isEqualTo(67_108_864L);
    Duration s = Duration.ofSeconds(1);
    assertThatThrownBy(
            () -> new ResolverSettings(null, List.of(), List.of(), Duration.ZERO, 1, s, 1))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> new ResolverSettings(null, List.of(), List.of(), Duration.ofSeconds(-1), 1, s, 1))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> new ResolverSettings(null, List.of(), List.of(), s, 1, Duration.ZERO, 1))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> new ResolverSettings(null, List.of(), List.of(), s, 1, Duration.ofSeconds(-1), 1))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new ResolverSettings(null, List.of(), List.of(), s, 0, s, 1))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new ResolverSettings(null, List.of(), List.of(), s, 1, s, 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(
            new ResolverSettings(
                    null, List.of(), List.of(Fixtures.base("https://a.example/")), s, 1, s, 1)
                .hasNetworkSources())
        .isTrue();
    assertThat(
            new ResolverSettings(
                    null, List.of(Fixtures.base("https://a.example/")), List.of(), s, 1, s, 1)
                .hasNetworkSources())
        .isTrue();
  }
}
