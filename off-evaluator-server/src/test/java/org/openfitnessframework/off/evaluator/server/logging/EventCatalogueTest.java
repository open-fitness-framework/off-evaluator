package org.openfitnessframework.off.evaluator.server.logging;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.slf4j.event.KeyValuePair;

/**
 * PROJ-13 AC-14, AC-15: the catalogue lists exactly the events the code logs, names no sensitive
 * field, and its check finds unlisted events and fields.
 */
class EventCatalogueTest {

  private static final EventCatalogue CATALOGUE = EventCatalogue.load();

  /** Main sources of the modules that log through the server's configuration. */
  private static final List<Path> SOURCES =
      List.of(Path.of("src/main/java"), Path.of("../off-evaluator-core/src/main/java"));

  private static final Pattern EVENT = Pattern.compile("\\.setMessage\\(\\s*\"([^\"]+)\"\\s*\\)");
  private static final Pattern FIELD = Pattern.compile("\\.addKeyValue\\(\\s*\"([^\"]+)\"");
  private static final Pattern OLD_STYLE =
      Pattern.compile("\\bLOG\\.(trace|debug|info|warn|error)\\(");

  /**
   * Field names that would carry a token, a body, policy or report content, key material, a query
   * string, an organisation or a claim value (AC-15).
   */
  private static final Set<String> SENSITIVE =
      Set.of(
          "token",
          "accesstoken",
          "authorization",
          "bearer",
          "password",
          "secret",
          "body",
          "requestbody",
          "content",
          "policy",
          "report",
          "request",
          "key",
          "privatekey",
          "jwk",
          "jwks",
          "x5c",
          "query",
          "querystring",
          "org",
          "organisation",
          "organization",
          "claims",
          "roles",
          "role",
          "aud",
          "iss",
          "email",
          "name",
          "message");

  @Test
  void listsEveryEventTheCodeLogsAndNoOther() throws IOException {
    Set<String> logged = new TreeSet<>();
    Set<String> fields = new TreeSet<>();
    List<String> oldStyle = new ArrayList<>();
    for (Path root : SOURCES) {
      try (Stream<Path> files = Files.walk(root)) {
        for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
          String text = Files.readString(file);
          Matcher event = EVENT.matcher(text);
          while (event.find()) {
            logged.add(event.group(1));
          }
          Matcher field = FIELD.matcher(text);
          while (field.find()) {
            fields.add(field.group(1));
          }
          if (OLD_STYLE.matcher(text).find()) {
            oldStyle.add(file.toString());
          }
        }
      }
    }
    Set<String> listed = new TreeSet<>(CATALOGUE.events().keySet());
    listed.remove(JsonLineEncoder.LIBRARY_EVENT);
    assertThat(logged).as("events logged in the code").isEqualTo(listed);
    Set<String> named = new TreeSet<>();
    CATALOGUE.events().values().forEach(e -> named.addAll(e.fields().keySet()));
    assertThat(named).containsAll(fields);
    assertThat(oldStyle).as("log calls without an event name").isEmpty();
  }

  @Test
  void namesNoSensitiveField() {
    for (EventCatalogue.Event event : CATALOGUE.events().values()) {
      for (String field : event.fields().keySet()) {
        if (event.name().equals(JsonLineEncoder.LIBRARY_EVENT) && field.equals("message")) {
          continue;
        }
        // PROJ-12 AC-21: a fixed value (stored, reused or refused), never policy content
        if (event.name().equals("open-trust.generated") && field.equals("policy")) {
          continue;
        }
        assertThat(SENSITIVE)
            .as(event.name() + "." + field)
            .doesNotContain(field.toLowerCase(Locale.ROOT));
      }
      if (!event.name().equals("policy.change")) {
        assertThat(event.fields()).as(event.name()).doesNotContainKey("sub");
      }
      assertThat(event.levels()).isSubsetOf("ERROR", "WARN", "INFO", "DEBUG").isNotEmpty();
    }
    assertThat(java.util.Objects.requireNonNull(CATALOGUE.events().get("policy.change")).fields())
        .containsKey("sub");
    assertThat(CATALOGUE.common()).containsExactlyInAnyOrder("ts", "level", "event", "requestId");
    assertThat(CATALOGUE.exceptionFields())
        .containsExactlyInAnyOrder("error", "stackTrace", "causes");
    assertThat(
            java.util.Objects.requireNonNull(CATALOGUE.events().get(JsonLineEncoder.LIBRARY_EVENT))
                .levels())
        .containsExactlyInAnyOrder("WARN", "ERROR");
  }

  @Test
  void checkFindsUnlistedEventsFieldsLevelsAndTypes() {
    LoggerContext context = new LoggerContext();
    LoggingEvent unknown = event(context, "org.openfitnessframework.off.evaluator.X", "no.such");
    assertThat(CATALOGUE.check(unknown)).singleElement().asString().contains("no.such");

    LoggingEvent field =
        event(context, "org.openfitnessframework.off.evaluator.X", "store.unavailable", Level.WARN);
    field.addKeyValuePair(new KeyValuePair("org", "acme"));
    assertThat(CATALOGUE.check(field)).singleElement().asString().contains("org");

    LoggingEvent level =
        event(
            context, "org.openfitnessframework.off.evaluator.X", "store.unavailable", Level.DEBUG);
    assertThat(CATALOGUE.check(level)).singleElement().asString().contains("level");

    LoggingEvent type = event(context, "org.openfitnessframework.off.evaluator.X", "http.request");
    type.addKeyValuePair(new KeyValuePair("status", "200"));
    assertThat(CATALOGUE.check(type)).singleElement().asString().contains("status");

    LoggingEvent library = event(context, "com.zaxxer.hikari.Pool", "anything");
    assertThat(CATALOGUE.check(library)).anyMatch(problem -> problem.contains("below WARN"));

    LoggingEvent thrown =
        event(context, "org.openfitnessframework.off.evaluator.X", "http.request");
    thrown.setThrowableProxy(
        new ch.qos.logback.classic.spi.ThrowableProxy(new IllegalStateException()));
    assertThat(CATALOGUE.check(thrown)).hasSize(3);

    LoggingEvent arguments =
        event(context, "org.openfitnessframework.off.evaluator.X", "http.request");
    arguments.setArgumentArray(new Object[] {1});
    assertThat(CATALOGUE.check(arguments)).singleElement().asString().contains("arguments");

    LoggingEvent fine = event(context, "org.openfitnessframework.off.evaluator.X", "http.request");
    fine.addKeyValuePair(new KeyValuePair("status", 200));
    fine.addKeyValuePair(new KeyValuePair("errors", List.of()));
    assertThat(CATALOGUE.check(fine)).singleElement().asString().contains("errors");
  }

  private static LoggingEvent event(LoggerContext context, String logger, String message) {
    return event(context, logger, message, Level.INFO);
  }

  private static LoggingEvent event(
      LoggerContext context, String logger, String message, Level level) {
    LoggingEvent event = new LoggingEvent();
    event.setLoggerContext(context);
    event.setLoggerName(logger);
    event.setLevel(level);
    event.setMessage(message);
    event.setMDCPropertyMap(Map.of());
    return event;
  }
}
