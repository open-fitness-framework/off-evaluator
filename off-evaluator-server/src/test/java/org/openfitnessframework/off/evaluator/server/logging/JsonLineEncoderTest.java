package org.openfitnessframework.off.evaluator.server.logging;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.event.KeyValuePair;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** PROJ-13 AC-1, AC-5, AC-7, AC-15, EC-5: the JSON line encoder. */
class JsonLineEncoderTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String PLANTED = "planted-secret-value";
  private final LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();

  private LoggingEvent event(String logger, Level level, String message) {
    LoggingEvent event = new LoggingEvent();
    event.setLoggerContext(context);
    event.setLoggerName(logger);
    event.setLevel(level);
    event.setMessage(message);
    event.setTimeStamp(1_765_382_400_123L);
    return event;
  }

  private static JsonNode encode(LoggingEvent event) {
    JsonLineEncoder encoder = new JsonLineEncoder();
    String line = new String(encoder.encode(event), StandardCharsets.UTF_8);
    assertThat(line).endsWith("\n").doesNotContain("\n\n");
    assertThat(line.strip()).doesNotContain("\n");
    return JSON.readTree(line);
  }

  @Test
  void writesCommonMembersAndTypedFields() {
    LoggingEvent event = event("org.openfitnessframework.off.evaluator.X", Level.INFO, "a.b");
    event.setMDCPropertyMap(Map.of("requestId", "req-1"));
    event.addKeyValuePair(new KeyValuePair("count", 3));
    event.addKeyValuePair(new KeyValuePair("big", 5_000_000_000L));
    event.addKeyValuePair(new KeyValuePair("flag", true));
    event.addKeyValuePair(new KeyValuePair("codes", List.of("A", "B")));
    event.addKeyValuePair(new KeyValuePair("none", null));
    event.addKeyValuePair(new KeyValuePair("text", "x"));
    event.addKeyValuePair(new KeyValuePair("event", "not-replaced"));

    JsonNode line = encode(event);

    assertThat(line.get("ts").asString()).isEqualTo("2025-12-10T16:00:00.123Z");
    assertThat(line.get("level").asString()).isEqualTo("INFO");
    assertThat(line.get("event").asString()).isEqualTo("a.b");
    assertThat(line.get("requestId").asString()).isEqualTo("req-1");
    assertThat(line.get("count").isInt()).isTrue();
    assertThat(line.get("big").asLong()).isEqualTo(5_000_000_000L);
    assertThat(line.get("flag").isBoolean()).isTrue();
    assertThat(line.get("codes").isArray()).isTrue();
    assertThat(line.get("codes").size()).isEqualTo(2);
    assertThat(line.get("none").isNull()).isTrue();
    assertThat(line.get("text").asString()).isEqualTo("x");
  }

  @Test
  void dropsARequestIdThatBreaksTheRule() {
    LoggingEvent event = event("org.openfitnessframework.off.evaluator.X", Level.INFO, "a.b");
    event.setMDCPropertyMap(Map.of("requestId", "bad id\n"));
    assertThat(encode(event).has("requestId")).isFalse();
  }

  @Test
  void writesAnExceptionWithFramesAndCauseClassesButNoMessage() {
    LoggingEvent event =
        event("org.openfitnessframework.off.evaluator.X", Level.ERROR, "http.unexpected-error");
    IllegalStateException thrown =
        new IllegalStateException(
            "outer " + PLANTED,
            new IOException("cause " + PLANTED, new IllegalArgumentException(PLANTED)));
    event.setThrowableProxy(new ch.qos.logback.classic.spi.ThrowableProxy(thrown));

    String text = new String(new JsonLineEncoder().encode(event), StandardCharsets.UTF_8);
    JsonNode line = JSON.readTree(text);

    assertThat(text).doesNotContain(PLANTED);
    assertThat(line.get("error").asString()).isEqualTo("java.lang.IllegalStateException");
    assertThat(line.get("stackTrace").isArray()).isTrue();
    JsonNode frame = line.get("stackTrace").get(0);
    assertThat(frame.get("class").asString()).isEqualTo(JsonLineEncoderTest.class.getName());
    assertThat(frame.get("method").asString())
        .isEqualTo("writesAnExceptionWithFramesAndCauseClassesButNoMessage");
    assertThat(frame.get("line").isInt()).isTrue();
    assertThat(line.get("causes").get(0).asString()).isEqualTo("java.io.IOException");
    assertThat(line.get("causes").get(1).asString())
        .isEqualTo("java.lang.IllegalArgumentException");
  }

  @Test
  void writesALibraryLineAsLibraryLog() {
    LoggingEvent event = event("org.eclipse.jetty.server.Server", Level.WARN, "port {} busy");
    event.setArgumentArray(new Object[] {8080});
    event.setThrowableProxy(
        new ch.qos.logback.classic.spi.ThrowableProxy(new IllegalStateException(PLANTED)));

    String text = new String(new JsonLineEncoder().encode(event), StandardCharsets.UTF_8);
    JsonNode line = JSON.readTree(text);

    assertThat(line.get("event").asString()).isEqualTo("library.log");
    assertThat(line.get("logger").asString()).isEqualTo("org.eclipse.jetty.server.Server");
    assertThat(line.get("message").asString()).isEqualTo("port 8080 busy");
    assertThat(line.get("error").asString()).isEqualTo("java.lang.IllegalStateException");
    assertThat(text).doesNotContain(PLANTED);
  }

  @Test
  void logsAUrlWithSchemeHostAndPathOnly() {
    LoggingEvent event = event("org.openfitnessframework.off.evaluator.X", Level.INFO, "a.b");
    event.addKeyValuePair(
        new KeyValuePair(
            "url", URI.create("https://user:pw@gw.example:8443/jwks.json?token=secret#frag")));

    String text = new String(new JsonLineEncoder().encode(event), StandardCharsets.UTF_8);

    assertThat(JSON.readTree(text).get("url").asString())
        .isEqualTo("https://gw.example:8443/jwks.json");
    assertThat(text).doesNotContain("token", "secret", "user", "pw@", "frag");
    assertThat(JsonLineEncoder.printable(URI.create("https://gw.example")))
        .isEqualTo("https://gw.example");
  }

  @Test
  void escapesQuotesBackslashesControlAndNonAsciiCharacters() {
    String sub = "a\"b\\c\u0001d\ne fég😀h\ud800i";
    LoggingEvent event = event("org.openfitnessframework.off.evaluator.X", Level.INFO, "a.b");
    event.addKeyValuePair(new KeyValuePair("sub", sub));

    String text = new String(new JsonLineEncoder().encode(event), StandardCharsets.UTF_8);

    assertThat(text.strip()).doesNotContain("\n", "\u0001");
    assertThat(JSON.readTree(text).get("sub").asString()).isEqualTo("a\"b\\c\u0001d\ne fég😀h�i");
  }

  @Test
  void writesOtherValuesAsText() {
    LoggingEvent event = event("org.openfitnessframework.off.evaluator.X", Level.INFO, "a.b");
    event.addKeyValuePair(new KeyValuePair("nan", Double.NaN));
    event.addKeyValuePair(new KeyValuePair("ratio", 0.5));
    event.addKeyValuePair(new KeyValuePair("level", Level.INFO));
    event.addKeyValuePair(new KeyValuePair("unit", java.util.concurrent.TimeUnit.SECONDS));
    event.addKeyValuePair(new KeyValuePair("array", new Object[] {1, "x"}));
    event.addKeyValuePair(new KeyValuePair("decimal", new java.math.BigDecimal("1.50")));

    JsonNode line = encode(event);

    assertThat(line.get("nan").asString()).isEqualTo("NaN");
    assertThat(line.get("ratio").asDouble()).isEqualTo(0.5);
    assertThat(line.get("level").asString()).isEqualTo("INFO");
    assertThat(line.get("unit").asString()).isEqualTo("SECONDS");
    assertThat(line.get("array").size()).isEqualTo(2);
    assertThat(line.get("decimal").isNumber()).isTrue();
  }
}
