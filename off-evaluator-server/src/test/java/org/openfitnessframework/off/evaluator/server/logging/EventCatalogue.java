package org.openfitnessframework.off.evaluator.server.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.slf4j.event.KeyValuePair;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The event catalogue {@code logging/events.json} and the check of a logged event against it. */
final class EventCatalogue {

  /** One event: its levels and its fields with their types. */
  record Event(String name, Set<String> levels, Map<String, Set<String>> fields) {}

  private final Map<String, Event> events;
  private final Set<String> common;
  private final Set<String> exception;

  private EventCatalogue(Map<String, Event> events, Set<String> common, Set<String> exception) {
    this.events = events;
    this.common = common;
    this.exception = exception;
  }

  /** Loads the catalogue from the class path. */
  static EventCatalogue load() {
    try (InputStream in =
        Objects.requireNonNull(
            EventCatalogue.class.getResourceAsStream("/logging/events.json"),
            "logging/events.json")) {
      JsonNode root = JsonMapper.builder().build().readTree(in);
      Map<String, Event> events = new LinkedHashMap<>();
      for (Map.Entry<String, JsonNode> entry : root.get("events").properties()) {
        Set<String> levels = new java.util.LinkedHashSet<>();
        entry.getValue().get("levels").forEach(level -> levels.add(level.asString()));
        Map<String, Set<String>> fields = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> field : entry.getValue().get("fields").properties()) {
          fields.put(field.getKey(), types(field.getValue().asString()));
        }
        events.put(entry.getKey(), new Event(entry.getKey(), levels, fields));
      }
      return new EventCatalogue(
          events,
          Set.copyOf(root.get("common").propertyNames()),
          Set.copyOf(root.get("exception").propertyNames()));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static Set<String> types(String description) {
    String types = description.split(":", 2)[0].strip();
    return Set.of(types.split("\\|"));
  }

  Map<String, Event> events() {
    return events;
  }

  Set<String> common() {
    return common;
  }

  Set<String> exceptionFields() {
    return exception;
  }

  /**
   * Checks a logged event: listed, at an allowed level, with only fields the catalogue names for
   * it, each of the named type.
   *
   * @return the problems, empty if it conforms
   */
  List<String> check(ILoggingEvent logged) {
    List<String> problems = new ArrayList<>();
    boolean own = JsonLineEncoder.isOwn(logged.getLoggerName());
    String name = own ? logged.getMessage() : JsonLineEncoder.LIBRARY_EVENT;
    Event event = events.get(name);
    if (event == null) {
      problems.add("event not in the catalogue: " + name + " (" + logged.getLoggerName() + ")");
      return problems;
    }
    if (!event.levels().contains(logged.getLevel().toString())) {
      problems.add(name + ": level " + logged.getLevel() + " not listed");
    }
    if (!own && !logged.getLevel().isGreaterOrEqual(Level.WARN)) {
      problems.add(name + ": a library line below WARN");
    }
    List<KeyValuePair> pairs = logged.getKeyValuePairs();
    if (pairs != null) {
      for (KeyValuePair pair : pairs) {
        Set<String> types = event.fields().get(pair.key);
        if (types == null || common.contains(pair.key)) {
          problems.add(name + ": field not in the catalogue: " + pair.key);
        } else if (!types.contains(type(pair.value))) {
          problems.add(name + ": field " + pair.key + " is " + type(pair.value) + ", not " + types);
        }
      }
    }
    if (logged.getThrowableProxy() != null) {
      for (String field : exception) {
        if (!event.fields().containsKey(field)) {
          problems.add(name + ": logs an exception, but the catalogue does not name " + field);
        }
      }
    }
    if (logged.getArgumentArray() != null && logged.getArgumentArray().length > 0 && own) {
      problems.add(name + ": message arguments instead of fields");
    }
    return problems;
  }

  static String type(@Nullable Object value) {
    return switch (value) {
      case null -> "null";
      case String s -> "string";
      case Integer i -> "integer";
      case Long l -> "integer";
      case Boolean b -> "boolean";
      case Collection<?> c -> "array";
      // the encoder writes a URL as text with scheme, host, port and path only
      case java.net.URI u -> "string";
      default -> value.getClass().getSimpleName();
    };
  }
}
