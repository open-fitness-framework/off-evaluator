package org.openfitnessframework.off.evaluator.resolve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.openfitnessframework.off.evaluator.resolve.Fixtures.bytes;
import static org.openfitnessframework.off.evaluator.resolve.Fixtures.hex;
import static org.openfitnessframework.off.evaluator.resolve.Fixtures.ref;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.slf4j.LoggerFactory;

/** AC-31: every fetch is logged with source, scheme, host, path, answer and duration only. */
class ResolverLogTest {

  @Test
  void logsEveryFetchWithoutQueryStringOrBytes() throws IOException {
    Logger logger = (Logger) LoggerFactory.getLogger(Resolver.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    byte[] secretContent = bytes("{\"secret-content\":true}");
    try (StubServer ofc = new StubServer();
        StubServer ids = new StubServer()) {
      ids.answer("/r.jwt?token=abc", StubServer.Reply.ok(secretContent));
      ofc.answer("/artifacts/sha256/" + hex(secretContent), StubServer.Reply.status(503));
      ArtifactRef report = ref(ids.base("ids.test") + "r.jwt?token=abc", secretContent);
      ArtifactRef profile = ref("https://cat.test/p", bytes("p"));
      Resolver resolver =
          new Resolver(
              Fixtures.settings(ofc.base("ofc.test"), List.of(), List.of(ids.base("ids.test"))),
              Fixtures.RULES,
              Fixtures.LOOPBACK,
              null,
              Clock.systemUTC());
      resolver.resolve(null, List.of(), new PinnedArtifacts(profile, profile, List.of(report)));
    } finally {
      logger.detachAppender(appender);
    }
    List<String> lines = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    assertThat(lines)
        .anySatisfy(line ->
            assertThat(line)
                .matches(
                    "fetch source=ofc scheme=http host=ofc\\.test path=/artifacts/sha256/"
                        + hex(secretContent)
                        + " answer=unavailable \\(status 503\\) durationMs=\\d+"))
        .anySatisfy(line ->
            assertThat(line)
                .matches(
                    "fetch source=id-location scheme=http host=ids\\.test path=/r\\.jwt"
                        + " answer=resolved durationMs=\\d+"))
        .anySatisfy(line -> assertThat(line).contains("answer=not-found"));
    assertThat(String.join("\n", lines)).doesNotContain("token", "abc", "secret-content", "?");
  }
}
