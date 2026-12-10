package org.openfitnessframework.off.evaluator.server.logging;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.StackTraceElementProxy;
import ch.qos.logback.core.encoder.EncoderBase;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.evaluator.observe.RequestId;
import org.slf4j.event.KeyValuePair;

/**
 * Writes each log event as one JSON object on one line (PROJ-13, AC-1): {@code ts} (RFC 3339, UTC,
 * milliseconds), {@code level}, {@code event}, {@code requestId} when there is one, then the
 * event's own fields with their JSON types. The OVA's own events use the event name as message and
 * key-value pairs as fields; a line of a library becomes {@code library.log} with {@code logger}
 * and {@code message} (AC-5).
 *
 * <p>Never written (AC-7, AC-15): an exception's message, of the exception or any cause; an
 * exception is {@code error} (its class), {@code stackTrace} (class, method and line of every
 * frame) and {@code causes} (the class of each cause). A {@link URI} value keeps scheme, host, port
 * and path, never user information, a query or a fragment.
 */
public final class JsonLineEncoder extends EncoderBase<ILoggingEvent> {

  /** Loggers below this name are the OVA's own; every other logger is a library's. */
  public static final String OWN_LOGGERS = "org.openfitnessframework.off.evaluator";

  /** The event of a library's line. */
  public static final String LIBRARY_EVENT = "library.log";

  /** Members every line has, which an event's own fields never replace. */
  static final Set<String> COMMON = Set.of("ts", "level", "event", RequestId.LOG_KEY);

  /** Members of a logged exception. */
  static final Set<String> EXCEPTION = Set.of("error", "stackTrace", "causes");

  private static final DateTimeFormatter TS =
      DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

  private static final byte[] NONE = new byte[0];

  @Override
  public byte[] headerBytes() {
    return NONE;
  }

  @Override
  public byte[] encode(ILoggingEvent event) {
    return (line(event) + "\n").getBytes(StandardCharsets.UTF_8);
  }

  @Override
  public byte[] footerBytes() {
    return NONE;
  }

  /**
   * The JSON object of an event, without the line break.
   *
   * @param event the event
   * @return the JSON text
   */
  public static String line(ILoggingEvent event) {
    StringBuilder json = new StringBuilder(256);
    json.append('{');
    member(json, "ts", TS.format(Instant.ofEpochMilli(event.getTimeStamp())), true);
    member(json, "level", event.getLevel().toString(), false);
    boolean own = isOwn(event.getLoggerName());
    String name = own ? event.getMessage() : LIBRARY_EVENT;
    member(json, "event", name == null ? "" : name, false);
    Map<String, String> context = event.getMDCPropertyMap();
    String requestId = context == null ? null : context.get(RequestId.LOG_KEY);
    if (RequestId.isValid(requestId)) {
      member(json, RequestId.LOG_KEY, requestId, false);
    }
    Set<String> written = new HashSet<>(COMMON);
    if (own) {
      List<KeyValuePair> pairs = event.getKeyValuePairs();
      if (pairs != null) {
        for (KeyValuePair pair : pairs) {
          if (pair.key != null && !EXCEPTION.contains(pair.key) && written.add(pair.key)) {
            member(json, pair.key, pair.value, false);
          }
        }
      }
    } else {
      member(json, "logger", event.getLoggerName(), false);
      String message = event.getFormattedMessage();
      member(json, "message", message == null ? "" : message, false);
    }
    IThrowableProxy thrown = event.getThrowableProxy();
    if (thrown != null) {
      exception(json, thrown);
    }
    json.append('}');
    return json.toString();
  }

  /**
   * Tells whether a logger is the OVA's own.
   *
   * @param logger the logger's name
   * @return {@code true} for the OVA's loggers
   */
  public static boolean isOwn(@Nullable String logger) {
    return logger != null && (logger.equals(OWN_LOGGERS) || logger.startsWith(OWN_LOGGERS + "."));
  }

  /** {@code error}, {@code stackTrace} and {@code causes}; never a message. */
  private static void exception(StringBuilder json, IThrowableProxy thrown) {
    member(json, "error", thrown.getClassName(), false);
    json.append(",\"stackTrace\":[");
    StackTraceElementProxy[] frames = thrown.getStackTraceElementProxyArray();
    if (frames != null) {
      for (int i = 0; i < frames.length; i++) {
        StackTraceElement frame = frames[i].getStackTraceElement();
        if (i > 0) {
          json.append(',');
        }
        json.append('{');
        member(json, "class", frame.getClassName(), true);
        member(json, "method", frame.getMethodName(), false);
        member(json, "line", frame.getLineNumber(), false);
        json.append('}');
      }
    }
    json.append("],\"causes\":[");
    Set<IThrowableProxy> seen = new HashSet<>();
    seen.add(thrown);
    boolean first = true;
    for (IThrowableProxy cause = thrown.getCause();
        cause != null && seen.add(cause);
        cause = cause.getCause()) {
      if (!first) {
        json.append(',');
      }
      first = false;
      string(json, cause.getClassName());
    }
    json.append(']');
  }

  private static void member(
      StringBuilder json, String name, @Nullable Object value, boolean first) {
    if (!first) {
      json.append(',');
    }
    string(json, name);
    json.append(':');
    value(json, value);
  }

  /** Writes a value with its JSON type. */
  static void value(StringBuilder json, @Nullable Object value) {
    switch (value) {
      case null -> json.append("null");
      case Boolean b -> json.append(b.booleanValue());
      case Integer n -> json.append(n.intValue());
      case Long n -> json.append(n.longValue());
      case Short n -> json.append(n.shortValue());
      case Byte n -> json.append(n.byteValue());
      case BigInteger n -> json.append(n);
      case BigDecimal n -> json.append(n.toPlainString());
      case Double d when Double.isFinite(d) -> json.append(d.doubleValue());
      case Float f when Float.isFinite(f) -> json.append(f.floatValue());
      case URI uri -> string(json, printable(uri));
      case Enum<?> e -> string(json, e.name());
      case Collection<?> items -> {
        json.append('[');
        boolean first = true;
        for (Object item : items) {
          if (!first) {
            json.append(',');
          }
          first = false;
          value(json, item);
        }
        json.append(']');
      }
      case Object[] items -> value(json, List.of(items));
      case Throwable t -> string(json, t.getClass().getName());
      default -> string(json, String.valueOf(value));
    }
  }

  /**
   * A URL as it may be logged: scheme, host, port and path only (AC-15).
   *
   * @param uri the URL
   * @return e.g. {@code https://gateway.example:8443/jwks.json}
   */
  public static String printable(URI uri) {
    StringBuilder text = new StringBuilder();
    if (uri.getScheme() != null) {
      text.append(uri.getScheme()).append(':');
    }
    if (uri.getHost() != null) {
      text.append("//").append(uri.getHost());
      if (uri.getPort() != -1) {
        text.append(':').append(uri.getPort());
      }
    }
    String path = uri.getRawPath();
    if (path != null) {
      text.append(path);
    }
    return text.toString();
  }

  /** Writes a JSON string; control characters, quotes and backslashes escaped (EC-5). */
  static void string(StringBuilder json, String text) {
    json.append('"');
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      switch (c) {
        case '"' -> json.append("\\\"");
        case '\\' -> json.append("\\\\");
        case '\n' -> json.append("\\n");
        case '\r' -> json.append("\\r");
        case '\t' -> json.append("\\t");
        default -> {
          if (c < 0x20 || c == 0x7f || c == ' ' || c == ' ') {
            json.append(String.format("\\u%04x", (int) c));
          } else if (Character.isSurrogate(c)) {
            boolean pair =
                Character.isHighSurrogate(c)
                    && i + 1 < text.length()
                    && Character.isLowSurrogate(text.charAt(i + 1));
            if (pair) {
              json.append(c).append(text.charAt(++i));
            } else {
              // a lone surrogate cannot be written as UTF-8
              json.append("\\ufffd");
            }
          } else {
            json.append(c);
          }
        }
      }
    }
    json.append('"');
  }
}
