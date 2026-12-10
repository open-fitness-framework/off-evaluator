package org.openfitnessframework.off.evaluator.server;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.evaluator.server.logging.JsonLineEncoder;
import org.slf4j.LoggerFactory;
import org.slf4j.event.KeyValuePair;

/** Captures the log events of the whole process while open; for tests. */
public final class LogCapture implements AutoCloseable {

  private final Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
  private final List<ILoggingEvent> captured = new CopyOnWriteArrayList<>();
  private final AppenderBase<ILoggingEvent> appender =
      new AppenderBase<>() {
        @Override
        protected void append(ILoggingEvent event) {
          // the log context is read lazily; take it while the logging thread still has it
          event.prepareForDeferredProcessing();
          captured.add(event);
        }
      };

  /** Starts capturing. */
  public LogCapture() {
    appender.start();
    root.addAppender(appender);
  }

  /** Every event so far. */
  public List<ILoggingEvent> events() {
    return List.copyOf(captured);
  }

  /** The events with this name so far. */
  public List<ILoggingEvent> events(String name) {
    return events().stream().filter(e -> name.equals(e.getMessage())).toList();
  }

  /** The only event with this name so far. */
  public ILoggingEvent single(String name) {
    List<ILoggingEvent> found = events(name);
    if (found.size() != 1) {
      throw new AssertionError("expected one " + name + ", got " + found.size() + ": " + names());
    }
    return found.getFirst();
  }

  /** The names of all events so far. */
  public List<String> names() {
    return events().stream().map(ILoggingEvent::getMessage).toList();
  }

  /** Every event so far as the JSON line it is written as. */
  public String lines() {
    JsonLineEncoder encoder = new JsonLineEncoder();
    StringBuilder text = new StringBuilder();
    for (ILoggingEvent event : events()) {
      text.append(new String(encoder.encode(event), StandardCharsets.UTF_8));
    }
    return text.toString();
  }

  /** The fields of an event. */
  public static Map<String, @Nullable Object> fields(ILoggingEvent event) {
    Map<String, @Nullable Object> fields = new HashMap<>();
    List<KeyValuePair> pairs = event.getKeyValuePairs();
    if (pairs != null) {
      for (KeyValuePair pair : pairs) {
        fields.put(pair.key, pair.value);
      }
    }
    return fields;
  }

  @Override
  public void close() {
    root.detachAppender(appender);
  }

  /**
   * A list appender that keeps the log context of every event.
   *
   * @return the appender, not started
   */
  public static ch.qos.logback.core.read.ListAppender<ILoggingEvent> listAppender() {
    return new ch.qos.logback.core.read.ListAppender<>() {
      @Override
      protected void append(ILoggingEvent event) {
        event.prepareForDeferredProcessing();
        super.append(event);
      }
    };
  }
}
