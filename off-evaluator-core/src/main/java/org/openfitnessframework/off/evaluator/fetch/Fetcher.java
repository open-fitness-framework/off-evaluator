package org.openfitnessframework.off.evaluator.fetch;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.evaluator.observe.RequestId;

/**
 * Fetches one URL with the controls of Section 13. The host is resolved here, every address is
 * checked, and the socket is opened to a checked address (TLS on top for {@code https}, with the
 * host name for SNI and the certificate check). One {@code GET}, no redirects, at most {@link
 * #MAX_BYTES} bytes within {@link #TIMEOUT} overall, unless other {@link FetchLimits} are given.
 * Thread-safe. A fetch on a thread that is interrupted ends early as a failure.
 *
 * <p>Not the JDK {@code HttpClient}: it resolves the host itself and cannot be pinned to the
 * checked address.
 */
public final class Fetcher {

  /** Most bytes of a response body: 256 KiB. */
  public static final int MAX_BYTES = 256 * 1024;

  /** Most time for one fetch, from resolving to the last byte. */
  public static final Duration TIMEOUT = Duration.ofSeconds(5);

  /** Most bytes of the status line and headers together. */
  static final int MAX_HEAD_BYTES = 16 * 1024;

  private final FetchRules rules;
  private final HostResolver resolver;
  private final int maxBytes;
  private final Duration connectTimeout;
  private final Duration timeout;
  private final int errorBodyBytes;
  private final SSLSocketFactory tls;

  /**
   * Creates the fetcher with the system resolver and the standard limits.
   *
   * @param rules allowlist and extra CA certificates
   */
  public Fetcher(FetchRules rules) {
    this(rules, HostResolver.SYSTEM, MAX_BYTES, TIMEOUT);
  }

  /**
   * Creates the fetcher.
   *
   * @param rules allowlist and extra CA certificates
   * @param resolver resolves host names
   * @param maxBytes most bytes of a body
   * @param timeout most time for one fetch
   */
  public Fetcher(FetchRules rules, HostResolver resolver, int maxBytes, Duration timeout) {
    this(rules, resolver, new FetchLimits(maxBytes, timeout, timeout, 0));
  }

  /**
   * Creates the fetcher with its own limits.
   *
   * @param rules allowlist and extra CA certificates
   * @param resolver resolves host names
   * @param limits size, connect and time limits, and how much of an error body is read
   */
  public Fetcher(FetchRules rules, HostResolver resolver, FetchLimits limits) {
    this.rules = Objects.requireNonNull(rules, "rules");
    this.resolver = Objects.requireNonNull(resolver, "resolver");
    this.maxBytes = limits.maxBytes();
    this.connectTimeout = limits.connectTimeout();
    this.timeout = limits.timeout();
    this.errorBodyBytes = limits.errorBodyBytes();
    this.tls = socketFactory(rules.extraCertificates());
  }

  /**
   * Fetches a checked location with {@code GET}.
   *
   * @param location the location
   * @param accept the {@code Accept} header
   * @return the body of a {@code 2xx} answer, or why the fetch failed
   */
  public FetchResult get(FetchLocation location, String accept) {
    return get(location.uri(), accept, Allowance.NONE, null);
  }

  /**
   * Fetches a checked location with {@code GET}, taking the bytes of a {@code 2xx} body from an
   * allowance as they arrive (PROJ-7, AC-39). A fetched body stays taken (exactly its length); for
   * a failure everything taken is given back. An exception of the allowance ends the fetch and is
   * passed on after giving back.
   *
   * @param location the location
   * @param accept the {@code Accept} header
   * @param allowance the allowance
   * @return the body of a {@code 2xx} answer, or why the fetch failed
   */
  public FetchResult get(FetchLocation location, String accept, Allowance allowance) {
    return get(location.uri(), accept, allowance, null);
  }

  /**
   * Fetches a checked location with {@code GET} and sends a request id in {@code X-Request-Id}
   * (PROJ-13, AC-9). Only fetches from the OFC pass one; a value that breaks the request id rule is
   * not sent.
   *
   * @param location the location
   * @param accept the {@code Accept} header
   * @param allowance the allowance
   * @param requestId the request id, {@code null} for none
   * @return the body of a {@code 2xx} answer, or why the fetch failed
   */
  public FetchResult get(
      FetchLocation location, String accept, Allowance allowance, @Nullable String requestId) {
    return get(location.uri(), accept, allowance, requestId);
  }

  /**
   * Fetches a URL with {@code GET}.
   *
   * @param url the URL
   * @param accept the {@code Accept} header
   * @return the body of a {@code 2xx} answer, or why the fetch failed
   */
  public FetchResult get(URI url, String accept) {
    return get(url, accept, Allowance.NONE, null);
  }

  private FetchResult get(URI url, String accept, Allowance allowance, @Nullable String requestId) {
    Taken taken = new Taken(allowance);
    try {
      FetchResult result = fetch(url, accept, taken, requestId);
      if (!(result instanceof FetchResult.Fetched)) {
        taken.giveAll();
      }
      return result;
    } catch (RuntimeException | Error e) {
      taken.giveAll();
      throw e;
    }
  }

  private FetchResult fetch(URI url, String accept, Taken taken, @Nullable String requestId) {
    if (rules.urlProblem(url).isPresent()) {
      return new FetchResult.Failed(FetchFailure.URL_REFUSED);
    }
    long deadline = System.nanoTime() + timeout.toNanos();
    String host = FetchRules.normalise(url.getHost());
    boolean https = url.getScheme().equalsIgnoreCase("https");
    int port = url.getPort() == -1 ? (https ? 443 : 80) : url.getPort();

    List<InetAddress> addresses;
    try {
      addresses = resolve(host, deadline);
    } catch (UnknownHostException e) {
      return new FetchResult.Failed(FetchFailure.UNRESOLVABLE);
    } catch (TimeoutException e) {
      return new FetchResult.Failed(FetchFailure.TIMEOUT);
    }
    if (addresses.isEmpty()) {
      return new FetchResult.Failed(FetchFailure.UNRESOLVABLE);
    }
    if (!rules.isAllowlisted(host)) {
      for (InetAddress address : addresses) {
        if (!isPublic(address)) {
          return new FetchResult.Failed(FetchFailure.ADDRESS_REFUSED);
        }
      }
    }

    Socket socket = null;
    for (InetAddress address : addresses) {
      int remaining = remainingMillis(deadline);
      if (remaining <= 0) {
        return new FetchResult.Failed(FetchFailure.TIMEOUT);
      }
      Socket candidate = new Socket();
      try {
        int connectMillis =
            (int)
                Math.max(
                    1, Math.min(remaining, Math.min(Integer.MAX_VALUE, connectTimeout.toMillis())));
        candidate.connect(new InetSocketAddress(address, port), connectMillis);
        socket = candidate;
        break;
      } catch (SocketTimeoutException e) {
        close(candidate);
        return new FetchResult.Failed(FetchFailure.TIMEOUT);
      } catch (IOException e) {
        close(candidate);
      }
    }
    if (socket == null) {
      return new FetchResult.Failed(FetchFailure.CONNECT_FAILED);
    }
    try (Socket open = https ? tls(socket, host, port, deadline) : socket) {
      return exchange(open, url, host, port, https, accept, deadline, taken, requestId);
    } catch (TlsFailure e) {
      return new FetchResult.Failed(FetchFailure.TLS_FAILED);
    } catch (SocketTimeoutException | DeadlineException e) {
      return new FetchResult.Failed(FetchFailure.TIMEOUT);
    } catch (TooLargeException e) {
      return new FetchResult.Failed(FetchFailure.TOO_LARGE);
    } catch (MalformedResponseException e) {
      return new FetchResult.Failed(FetchFailure.MALFORMED_RESPONSE);
    } catch (IOException e) {
      return new FetchResult.Failed(FetchFailure.CONNECT_FAILED);
    } finally {
      close(socket);
    }
  }

  /**
   * Tells whether an address is public: not loopback, private, link-local, unique-local,
   * unspecified or multicast.
   *
   * @param address the address
   * @return {@code true} if public
   */
  static boolean isPublic(InetAddress address) {
    if (address.isLoopbackAddress()
        || address.isSiteLocalAddress()
        || address.isLinkLocalAddress()
        || address.isAnyLocalAddress()
        || address.isMulticastAddress()) {
      return false;
    }
    byte[] bytes = address.getAddress();
    if (address instanceof Inet6Address) {
      // unique-local fc00::/7
      return (bytes[0] & 0xfe) != 0xfc;
    }
    // 0.0.0.0/8: "this network", unspecified
    return bytes[0] != 0;
  }

  private List<InetAddress> resolve(String host, long deadline)
      throws UnknownHostException, TimeoutException {
    ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    try {
      Future<List<InetAddress>> future = executor.submit(() -> resolver.resolve(host));
      return List.copyOf(future.get(Math.max(1, remainingMillis(deadline)), TimeUnit.MILLISECONDS));
    } catch (ExecutionException e) {
      throw new UnknownHostException("cannot resolve the host");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new UnknownHostException("interrupted while resolving the host");
    } finally {
      executor.shutdownNow();
    }
  }

  private SSLSocket tls(Socket socket, String host, int port, long deadline) throws IOException {
    try {
      SSLSocket ssl = (SSLSocket) tls.createSocket(socket, host, port, true);
      SSLParameters parameters = ssl.getSSLParameters();
      parameters.setEndpointIdentificationAlgorithm("HTTPS");
      if (!isIpLiteral(host)) {
        parameters.setServerNames(List.of(new SNIHostName(host)));
      }
      ssl.setSSLParameters(parameters);
      ssl.setSoTimeout(Math.max(1, remainingMillis(deadline)));
      ssl.startHandshake();
      return ssl;
    } catch (SocketTimeoutException e) {
      throw e;
    } catch (SSLException | IllegalArgumentException e) {
      throw new TlsFailure();
    }
  }

  private FetchResult exchange(
      Socket socket,
      URI url,
      String host,
      int port,
      boolean https,
      String accept,
      long deadline,
      Taken taken,
      @Nullable String requestId)
      throws IOException {
    String path = url.getRawPath() == null || url.getRawPath().isEmpty() ? "/" : url.getRawPath();
    if (url.getRawQuery() != null) {
      path += "?" + url.getRawQuery();
    }
    boolean defaultPort = port == (https ? 443 : 80);
    String hostHeader =
        (host.contains(":") ? "[" + host + "]" : host) + (defaultPort ? "" : ":" + port);
    String request =
        "GET "
            + path
            + " HTTP/1.1\r\nHost: "
            + hostHeader
            + "\r\nAccept: "
            + accept
            + "\r\nAccept-Encoding: identity\r\nUser-Agent: off-evaluator\r\nConnection: close\r\n"
            + (RequestId.isValid(requestId) ? RequestId.HEADER + ": " + requestId + "\r\n" : "")
            + "\r\n";
    OutputStream out = socket.getOutputStream();
    out.write(request.getBytes(StandardCharsets.US_ASCII));
    out.flush();

    Reader in = new Reader(socket, deadline, taken);
    String statusLine = in.line();
    int status = status(statusLine);
    String contentType = null;
    long contentLength = -1;
    boolean chunked = false;
    for (String line = in.line(); !line.isEmpty(); line = in.line()) {
      int colon = line.indexOf(':');
      if (colon <= 0) {
        throw new MalformedResponseException();
      }
      String name = line.substring(0, colon).strip().toLowerCase(Locale.ROOT);
      String value = line.substring(colon + 1).strip();
      switch (name) {
        case "content-type" -> contentType = value;
        case "content-length" -> contentLength = contentLength(value, contentLength);
        case "transfer-encoding" -> chunked = value.toLowerCase(Locale.ROOT).endsWith("chunked");
        default -> {
          // other headers are not needed
        }
      }
    }
    if (status >= 300 && status < 400) {
      return new FetchResult.Failed(FetchFailure.REDIRECT, status);
    }
    if (status < 200 || status >= 300) {
      return new FetchResult.Failed(
          FetchFailure.HTTP_STATUS, status, errorBody(in, chunked, contentLength));
    }
    byte[] body;
    if (chunked) {
      body = in.chunked(maxBytes, true);
    } else if (contentLength >= 0) {
      if (contentLength > maxBytes) {
        throw new TooLargeException();
      }
      taken.reserve(contentLength);
      body = in.exactly((int) contentLength);
    } else {
      body = in.untilEnd(maxBytes, true);
    }
    taken.settle(body.length);
    return new FetchResult.Fetched(status, contentType, body);
  }

  /** Reads a short error body; anything unusual gives an empty one, never another failure. */
  private byte[] errorBody(Reader in, boolean chunked, long contentLength) {
    if (errorBodyBytes == 0) {
      return new byte[0];
    }
    try {
      if (chunked) {
        return in.chunked(errorBodyBytes, false);
      }
      if (contentLength >= 0) {
        return contentLength > errorBodyBytes ? new byte[0] : in.exactly((int) contentLength);
      }
      return in.untilEnd(errorBodyBytes, false);
    } catch (IOException e) {
      return new byte[0];
    }
  }

  private static int status(String statusLine) throws MalformedResponseException {
    String[] parts = statusLine.split(" ", 3);
    if (parts.length < 2
        || !parts[0].startsWith("HTTP/1.")
        || parts[1].length() != 3
        || !parts[1].chars().allMatch(c -> c >= '0' && c <= '9')) {
      throw new MalformedResponseException();
    }
    return Integer.parseInt(parts[1]);
  }

  private static long contentLength(String value, long previous) throws MalformedResponseException {
    if (value.isEmpty()
        || value.length() > 18
        || !value.chars().allMatch(c -> c >= '0' && c <= '9')) {
      throw new MalformedResponseException();
    }
    long length = Long.parseLong(value);
    if (previous >= 0 && previous != length) {
      throw new MalformedResponseException();
    }
    return length;
  }

  private static boolean isIpLiteral(String host) {
    return host.contains(":") || host.chars().allMatch(c -> c == '.' || (c >= '0' && c <= '9'));
  }

  private static int remainingMillis(long deadline) {
    long nanos = deadline - System.nanoTime();
    return nanos <= 0 ? 0 : (int) Math.max(1, Math.min(Integer.MAX_VALUE, nanos / 1_000_000));
  }

  private static void close(@Nullable Socket socket) {
    if (socket != null) {
      try {
        socket.close();
      } catch (IOException e) {
        // nothing left to do
      }
    }
  }

  private static SSLSocketFactory socketFactory(List<X509Certificate> extra) {
    try {
      if (extra.isEmpty()) {
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, null, null);
        return context.getSocketFactory();
      }
      TrustManagerFactory jdk =
          TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
      jdk.init((KeyStore) null);
      KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
      store.load(null, null);
      int n = 0;
      for (var manager : jdk.getTrustManagers()) {
        if (manager instanceof X509TrustManager x509) {
          for (X509Certificate certificate : x509.getAcceptedIssuers()) {
            store.setCertificateEntry("jdk-" + n++, certificate);
          }
        }
      }
      for (X509Certificate certificate : extra) {
        store.setCertificateEntry("extra-" + n++, certificate);
      }
      TrustManagerFactory combined =
          TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
      combined.init(store);
      SSLContext context = SSLContext.getInstance("TLS");
      context.init(null, combined.getTrustManagers(), null);
      return context.getSocketFactory();
    } catch (GeneralSecurityException | IOException e) {
      throw new IllegalStateException("cannot set up TLS", e);
    }
  }

  /** Reads a response within the deadline. */
  private static final class Reader {
    private final Socket socket;
    private final InputStream in;
    private final long deadline;
    private final Taken taken;
    private int headBytes;

    Reader(Socket socket, long deadline, Taken taken) throws IOException {
      this.socket = socket;
      this.in = socket.getInputStream();
      this.deadline = deadline;
      this.taken = taken;
    }

    private int read() throws IOException {
      int remaining = remainingMillis(deadline);
      if (remaining <= 0) {
        throw new DeadlineException();
      }
      socket.setSoTimeout(remaining);
      return in.read();
    }

    private int read(byte[] buffer, int offset, int length) throws IOException {
      int remaining = remainingMillis(deadline);
      if (remaining <= 0) {
        throw new DeadlineException();
      }
      socket.setSoTimeout(remaining);
      return in.read(buffer, offset, length);
    }

    /** A line of the head, without CRLF. */
    String line() throws IOException {
      StringBuilder line = new StringBuilder();
      while (true) {
        int b = read();
        if (b < 0) {
          throw new MalformedResponseException();
        }
        if (++headBytes > MAX_HEAD_BYTES) {
          throw new MalformedResponseException();
        }
        if (b == '\n') {
          int end = line.length();
          if (end > 0 && line.charAt(end - 1) == '\r') {
            line.setLength(end - 1);
          }
          return line.toString();
        }
        line.append((char) b);
      }
    }

    byte[] exactly(int length) throws IOException {
      byte[] body = new byte[length];
      int done = 0;
      while (done < length) {
        int n = read(body, done, length - done);
        if (n < 0) {
          throw new MalformedResponseException();
        }
        done += n;
      }
      return body;
    }

    byte[] untilEnd(int max, boolean counted) throws IOException {
      ByteArrayOutputStream body = new ByteArrayOutputStream();
      byte[] buffer = new byte[8192];
      while (true) {
        if (counted) {
          taken.reserve((long) body.size() + buffer.length);
        }
        int n = read(buffer, 0, buffer.length);
        if (n < 0) {
          break;
        }
        body.write(buffer, 0, n);
        if (body.size() > max) {
          throw new TooLargeException();
        }
      }
      return body.toByteArray();
    }

    byte[] chunked(int max, boolean counted) throws IOException {
      ByteArrayOutputStream body = new ByteArrayOutputStream();
      while (true) {
        headBytes = 0;
        String sizeLine = line();
        int semicolon = sizeLine.indexOf(';');
        String hex = (semicolon >= 0 ? sizeLine.substring(0, semicolon) : sizeLine).strip();
        if (hex.isEmpty()
            || hex.length() > 7
            || !hex.chars().allMatch(c -> Character.digit(c, 16) >= 0)) {
          throw hex.length() > 7 ? new TooLargeException() : new MalformedResponseException();
        }
        int size = Integer.parseInt(hex, 16);
        if (size == 0) {
          // trailers until the empty line
          for (String trailer = line(); !trailer.isEmpty(); trailer = line()) {
            headBytes = 0;
          }
          return body.toByteArray();
        }
        if (body.size() + (long) size > max) {
          throw new TooLargeException();
        }
        if (counted) {
          taken.reserve((long) body.size() + size);
        }
        body.write(exactly(size));
        if (!line().isEmpty()) {
          throw new MalformedResponseException();
        }
      }
    }
  }

  /**
   * The bytes one fetch took from its allowance: in steps of {@link #STEP} ahead of the bytes read,
   * settled to the body's length at the end.
   */
  private static final class Taken {
    private static final long STEP = 64 * 1024;
    private final Allowance allowance;
    private long taken;

    Taken(Allowance allowance) {
      this.allowance = allowance;
    }

    /** Makes sure at least {@code total} bytes are taken. */
    void reserve(long total) throws IOException {
      if (total <= taken) {
        return;
      }
      long amount = Math.max(total - taken, allowance.equals(Allowance.NONE) ? 0 : STEP);
      try {
        allowance.take(amount);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new InterruptedIOException("interrupted while waiting for bytes");
      }
      taken += amount;
    }

    /** Keeps exactly the body's bytes taken. */
    void settle(long length) {
      if (taken > length) {
        allowance.give(taken - length);
        taken = length;
      } else if (taken < length) {
        // never happens: every body byte was reserved before it was read
        throw new IllegalStateException("body bytes were not reserved");
      }
    }

    void giveAll() {
      if (taken > 0) {
        allowance.give(taken);
        taken = 0;
      }
    }
  }

  /** The answer is not valid HTTP/1.1. */
  private static final class MalformedResponseException extends IOException {
    private static final long serialVersionUID = 1L;

    MalformedResponseException() {
      super("malformed response", null);
    }
  }

  /** The answer is larger than the limit. */
  private static final class TooLargeException extends IOException {
    private static final long serialVersionUID = 1L;

    TooLargeException() {
      super("response too large", null);
    }
  }

  /** The deadline passed between two reads. */
  private static final class DeadlineException extends IOException {
    private static final long serialVersionUID = 1L;

    DeadlineException() {
      super("deadline passed", null);
    }
  }

  /** The TLS handshake failed. */
  private static final class TlsFailure extends IOException {
    private static final long serialVersionUID = 1L;

    TlsFailure() {
      super("TLS handshake failed", null);
    }
  }
}
