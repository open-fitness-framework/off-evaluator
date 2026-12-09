package org.openfitnessframework.off.evaluator.server.http;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.evaluator.fetch.Allowance;

/**
 * Reads the body of {@code POST /v1/evaluations} (AC-12 to AC-15, AC-37, EC-10): the raw request as
 * {@code application/json}, or {@code multipart/form-data} with one {@code request} part and any
 * number of {@code file} parts. Bytes are used exactly as received. The body limit and the byte
 * budget apply as the bytes arrive, with or without {@code Content-Length}.
 */
final class EvaluationBody {

  /** Most {@code file} parts. */
  static final int MAX_FILES = 10_001;

  /** Bytes read and taken from the budget at a time. */
  static final int STEP = 64 * 1024;

  /** Most bytes of the headers of one part. */
  static final int MAX_PART_HEAD = 16 * 1024;

  private static final byte[] CRLF = {'\r', '\n'};

  /** The media types of the body. */
  enum Kind {
    JSON,
    MULTIPART
  }

  /**
   * The parts of a body.
   *
   * @param request the evaluation request
   * @param files the supplied files
   */
  // the bytes are handed on unchanged
  @SuppressWarnings("ArrayRecordComponent")
  record Parts(byte[] request, List<byte[]> files) {}

  /** The body cannot be used; the problem says why. */
  static final class Refused extends Exception {
    private static final long serialVersionUID = 1L;
    private final ProblemCode code;

    Refused(ProblemCode code) {
      super(code.name(), null, false, false);
      this.code = code;
    }

    ProblemCode code() {
      return code;
    }
  }

  private EvaluationBody() {}

  /**
   * The kind of a {@code Content-Type}.
   *
   * @param contentType the header, or {@code null}
   * @return the kind; empty for any other media type (415)
   */
  static Optional<Kind> kind(@Nullable String contentType) {
    if (contentType == null) {
      return Optional.empty();
    }
    String type = contentType.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
    return switch (type) {
      case "application/json" -> Optional.of(Kind.JSON);
      case "multipart/form-data" -> Optional.of(Kind.MULTIPART);
      default -> Optional.empty();
    };
  }

  /**
   * Reads and splits a body. Every byte read stays taken from the allowance; the caller gives the
   * bytes back by closing the lease.
   *
   * @param in the body stream
   * @param contentLength the declared length, or {@code -1}
   * @param contentType the header
   * @param kind its kind
   * @param maxBytes the body limit
   * @param allowance the evaluation's share of the byte budget
   * @return the parts
   * @throws Refused {@code 413 REQUEST_TOO_LARGE} or {@code 400 INVALID_BODY}
   * @throws IOException if reading fails
   * @throws InterruptedException if interrupted while waiting for the budget
   */
  static Parts read(
      InputStream in,
      long contentLength,
      String contentType,
      Kind kind,
      long maxBytes,
      Allowance allowance)
      throws Refused, IOException, InterruptedException {
    byte[] body = readAll(in, contentLength, maxBytes, allowance);
    if (kind == Kind.JSON) {
      return new Parts(body, List.of());
    }
    byte[] boundary = boundary(contentType);
    // the parts are copies: take their room while the body is still held, then give the body back
    allowance.take(body.length);
    Parts parts;
    try {
      parts = split(body, boundary);
    } catch (Refused e) {
      allowance.give(body.length);
      throw e;
    }
    long kept = parts.request().length;
    for (byte[] file : parts.files()) {
      kept += file.length;
    }
    allowance.give(2L * body.length - kept);
    return parts;
  }

  private static byte[] readAll(
      InputStream in, long contentLength, long maxBytes, Allowance allowance)
      throws Refused, IOException, InterruptedException {
    // one more byte than the limit shows that a body without length is too large
    long limit = Math.min(maxBytes, Integer.MAX_VALUE - 16L);
    if (contentLength > limit) {
      throw new Refused(ProblemCode.REQUEST_TOO_LARGE);
    }
    if (contentLength >= 0) {
      allowance.take(contentLength);
      byte[] body = new byte[(int) contentLength];
      int done = 0;
      while (done < body.length) {
        int n = in.read(body, done, Math.min(STEP, body.length - done));
        if (n < 0) {
          throw new IOException("the body ended early");
        }
        done += n;
      }
      return body;
    }
    byte[] buffer = new byte[STEP];
    int size = 0;
    long taken = 0;
    while (true) {
      if (size == buffer.length) {
        buffer = Arrays.copyOf(buffer, (int) Math.min(buffer.length * 2L, limit + 1));
      }
      int length = Math.min(STEP, buffer.length - size);
      if (size + (long) length > taken) {
        allowance.take(size + (long) length - taken);
        taken = size + (long) length;
      }
      int n = in.read(buffer, size, length);
      if (n < 0) {
        break;
      }
      size += n;
      if (size > limit) {
        throw new Refused(ProblemCode.REQUEST_TOO_LARGE);
      }
    }
    allowance.give(taken - size);
    return buffer.length == size ? buffer : Arrays.copyOf(buffer, size);
  }

  /** The {@code boundary} parameter (RFC 2046: 1 to 70 characters, maybe quoted). */
  static byte[] boundary(String contentType) throws Refused {
    String[] params = contentType.split(";", -1);
    for (int i = 1; i < params.length; i++) {
      String param = params[i].strip();
      int eq = param.indexOf('=');
      if (eq > 0 && param.substring(0, eq).strip().equalsIgnoreCase("boundary")) {
        String value = param.substring(eq + 1).strip();
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
          value = value.substring(1, value.length() - 1);
        }
        if (value.isEmpty()
            || value.length() > 70
            || !value.chars().allMatch(c -> c > 31 && c < 127)) {
          throw new Refused(ProblemCode.INVALID_BODY);
        }
        return ("--" + value).getBytes(StandardCharsets.US_ASCII);
      }
    }
    throw new Refused(ProblemCode.INVALID_BODY);
  }

  /** Splits a multipart body at its delimiters. */
  static Parts split(byte[] body, byte[] dash) throws Refused {
    // the first delimiter: at the start, or after a preamble ending in CRLF
    int at;
    if (startsWith(body, 0, dash)) {
      at = 0;
    } else {
      int found = indexOf(body, delimiter(dash), 0);
      if (found < 0) {
        throw new Refused(ProblemCode.INVALID_BODY);
      }
      at = found + 2;
    }
    byte[] delimiter = delimiter(dash);
    byte[] request = null;
    List<byte[]> files = new ArrayList<>();
    int position = at + dash.length;
    while (true) {
      if (startsWith(body, position, new byte[] {'-', '-'})) {
        // close delimiter; the epilogue is ignored
        return finish(request, files);
      }
      position = skipPadding(body, position);
      if (!startsWith(body, position, CRLF)) {
        throw new Refused(ProblemCode.INVALID_BODY);
      }
      position += 2;
      int headEnd = indexOf(body, new byte[] {'\r', '\n', '\r', '\n'}, position, MAX_PART_HEAD);
      String name;
      int contentStart;
      if (startsWith(body, position, CRLF)) {
        throw new Refused(ProblemCode.INVALID_BODY);
      }
      if (headEnd < 0) {
        throw new Refused(ProblemCode.INVALID_BODY);
      }
      name = partName(new String(body, position, headEnd - position, StandardCharsets.ISO_8859_1));
      contentStart = headEnd + 4;
      int end = indexOf(body, delimiter, contentStart);
      if (end < 0) {
        throw new Refused(ProblemCode.INVALID_BODY);
      }
      byte[] content = Arrays.copyOfRange(body, contentStart, end);
      switch (name) {
        case "request" -> {
          if (request != null) {
            throw new Refused(ProblemCode.INVALID_BODY);
          }
          request = content;
        }
        case "file" -> {
          if (files.size() >= MAX_FILES) {
            throw new Refused(ProblemCode.REQUEST_TOO_LARGE);
          }
          files.add(content);
        }
        default -> throw new Refused(ProblemCode.INVALID_BODY);
      }
      position = end + delimiter.length;
    }
  }

  private static Parts finish(byte @Nullable [] request, List<byte[]> files) throws Refused {
    if (request == null) {
      throw new Refused(ProblemCode.INVALID_BODY);
    }
    return new Parts(request, files);
  }

  /** The {@code name} of the part's {@code Content-Disposition: form-data}. */
  static String partName(String head) throws Refused {
    String name = null;
    for (String line : head.split("\r\n", -1)) {
      int colon = line.indexOf(':');
      if (colon <= 0) {
        throw new Refused(ProblemCode.INVALID_BODY);
      }
      if (!line.substring(0, colon).strip().equalsIgnoreCase("content-disposition")) {
        continue;
      }
      if (name != null) {
        throw new Refused(ProblemCode.INVALID_BODY);
      }
      String[] params = line.substring(colon + 1).split(";", -1);
      if (!params[0].strip().equalsIgnoreCase("form-data")) {
        throw new Refused(ProblemCode.INVALID_BODY);
      }
      for (int i = 1; i < params.length; i++) {
        String param = params[i].strip();
        int eq = param.indexOf('=');
        if (eq > 0 && param.substring(0, eq).strip().equalsIgnoreCase("name")) {
          String value = param.substring(eq + 1).strip();
          if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length() - 1);
          }
          name = value;
        }
      }
      if (name == null) {
        throw new Refused(ProblemCode.INVALID_BODY);
      }
    }
    if (name == null) {
      throw new Refused(ProblemCode.INVALID_BODY);
    }
    return name;
  }

  private static byte[] delimiter(byte[] dash) {
    byte[] delimiter = new byte[dash.length + 2];
    delimiter[0] = '\r';
    delimiter[1] = '\n';
    System.arraycopy(dash, 0, delimiter, 2, dash.length);
    return delimiter;
  }

  private static int skipPadding(byte[] body, int position) {
    int p = position;
    while (p < body.length && (body[p] == ' ' || body[p] == '\t')) {
      p++;
    }
    return p;
  }

  private static boolean startsWith(byte[] body, int position, byte[] prefix) {
    if (position < 0 || position + prefix.length > body.length) {
      return false;
    }
    for (int i = 0; i < prefix.length; i++) {
      if (body[position + i] != prefix[i]) {
        return false;
      }
    }
    return true;
  }

  private static int indexOf(byte[] body, byte[] needle, int from) {
    return indexOf(body, needle, from, Integer.MAX_VALUE);
  }

  /** The first position of {@code needle} at or after {@code from} and before {@code from+max}. */
  private static int indexOf(byte[] body, byte[] needle, int from, int max) {
    long limit = Math.min((long) body.length - needle.length, (long) from + max);
    byte first = needle[0];
    for (int i = from; i <= limit; i++) {
      if (body[i] == first && startsWith(body, i, needle)) {
        return i;
      }
    }
    return -1;
  }
}
