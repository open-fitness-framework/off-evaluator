package org.openfitnessframework.off.evaluator.resolve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.openfitnessframework.off.evaluator.resolve.Fixtures.bytes;
import static org.openfitnessframework.off.evaluator.resolve.Fixtures.hex;
import static org.openfitnessframework.off.evaluator.resolve.Fixtures.ref;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.evaluator.fetch.Allowance;
import org.openfitnessframework.off.evaluator.observe.CoreMetrics;
import org.slf4j.LoggerFactory;
import org.slf4j.event.KeyValuePair;

/**
 * PROJ-6 AC-31 and PROJ-13 AC-9, AC-13: every fetch is one {@code artifact.fetch} event with
 * source, scheme, host, path, answer and duration only, at DEBUG for the artifact or a not-found
 * answer and at WARN otherwise; only the OFC gets the request id; each source's answer is counted.
 */
class ResolverLogTest {

  @Test
  void logsEveryFetchWithoutQueryStringOrBytesAndSendsTheRequestIdOnlyToTheOfc()
      throws IOException {
    Logger logger = (Logger) LoggerFactory.getLogger(Resolver.class);
    Level before = logger.getLevel();
    logger.setLevel(Level.DEBUG);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    byte[] secretContent = bytes("{\"secret-content\":true}");
    byte[] missing = bytes("{\"missing\":true}");
    Map<String, Integer> counted = new ConcurrentHashMap<>();
    CoreMetrics metrics =
        new CoreMetrics() {
          @Override
          public void artifactResolution(String source, String result) {
            counted.merge(source + "/" + result, 1, Integer::sum);
          }
        };
    try (StubServer ofc = new StubServer();
        StubServer mirror = new StubServer();
        StubServer ids = new StubServer()) {
      ids.answer("/r.jwt?token=abc", StubServer.Reply.ok(secretContent));
      ofc.answer("/artifacts/sha256/" + hex(secretContent), StubServer.Reply.status(503));
      ArtifactRef report = ref(ids.base("ids.test") + "r.jwt?token=abc", secretContent);
      ArtifactRef absent = ref("https://cat.test/absent", missing);
      ArtifactRef profile = ref("https://cat.test/p", bytes("p"));
      Resolver resolver =
          new Resolver(
              Fixtures.settings(
                  ofc.base("ofc.test"),
                  List.of(mirror.base("mirror1.test")),
                  List.of(ids.base("ids.test"))),
              Fixtures.RULES,
              Fixtures.LOOPBACK,
              null,
              Clock.systemUTC(),
              Resolver.MAX_TOTAL_BYTES,
              metrics);
      resolver.resolve(
          null,
          List.of(),
          new PinnedArtifacts(profile, profile, List.of(report, absent)),
          Allowance.NONE,
          "req-1.A_b");

      assertThat(ofc.requestIds.values()).isNotEmpty().allMatch("req-1.A_b"::equals);
      assertThat(mirror.requestIds.values()).isNotEmpty().allMatch(String::isEmpty);
      assertThat(ids.requestIds.values()).isNotEmpty().allMatch(String::isEmpty);
    } finally {
      logger.detachAppender(appender);
      logger.setLevel(before);
    }
    List<ILoggingEvent> events = appender.list;
    assertThat(events).allSatisfy(e -> assertThat(e.getMessage()).isEqualTo("artifact.fetch"));
    assertThat(events)
        .anySatisfy(e -> {
          assertThat(e.getLevel()).isEqualTo(Level.WARN);
          assertThat(fields(e))
              .containsEntry("source", "ofc")
              .containsEntry("scheme", "http")
              .containsEntry("host", "ofc.test")
              .containsEntry("path", "/artifacts/sha256/" + hex(secretContent))
              .containsEntry("answer", "unavailable")
              .containsEntry("cause", "status 503")
              .containsKey("durationMs");
          assertThat(e.getMDCPropertyMap()).containsEntry("requestId", "req-1.A_b");
        })
        .anySatisfy(e -> {
          assertThat(e.getLevel()).isEqualTo(Level.DEBUG);
          assertThat(fields(e))
              .containsEntry("source", "id-location")
              .containsEntry("host", "ids.test")
              .containsEntry("path", "/r.jwt")
              .containsEntry("answer", "resolved");
        })
        .anySatisfy(e -> {
          assertThat(e.getLevel()).isEqualTo(Level.DEBUG);
          assertThat(fields(e)).containsEntry("answer", "not-found");
        });
    String all = events.stream().map(e -> fields(e).toString()).reduce("", String::concat);
    assertThat(all).doesNotContain("token", "abc", "secret-content", "?");
    assertThat(counted)
        .containsEntry("ofc/unavailable", 1)
        .containsEntry("id/resolved", 1)
        .containsEntry("mirror/not-found", 3);
  }

  @Test
  void namesSourcesForTheMetrics() {
    assertThat(Resolver.metricSource(Resolver.SUPPLIED)).isEqualTo("supplied");
    assertThat(Resolver.metricSource(Resolver.POLICY_STORE)).isEqualTo("store");
    assertThat(Resolver.metricSource(Resolver.OFC)).isEqualTo("ofc");
    assertThat(Resolver.metricSource("mirror-2")).isEqualTo("mirror");
    assertThat(Resolver.metricSource(Resolver.ID_LOCATION)).isEqualTo("id");
  }

  private static Map<String, Object> fields(ILoggingEvent event) {
    Map<String, Object> fields = new HashMap<>();
    for (KeyValuePair pair : event.getKeyValuePairs()) {
      fields.put(pair.key, pair.value);
    }
    return fields;
  }
}
