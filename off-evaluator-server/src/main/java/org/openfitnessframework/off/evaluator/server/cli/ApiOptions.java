package org.openfitnessframework.off.evaluator.server.cli;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Option;

/**
 * The connection options of {@code ova policy draft} and {@code publish} (PROJ-15, AC-12 to AC-14):
 * the OVA's base URL, the file holding the token, and extra CA certificates. Each option falls back
 * to its environment variable. The token is never taken from an option or a variable itself.
 */
final class ApiOptions {

  static final String API_URL = "OVA_API_URL";
  static final String TOKEN_FILE = "OVA_API_TOKEN_FILE";
  static final String CA_FILE = "OVA_API_CA_FILE";

  /** Largest token file read: a token is far smaller. */
  static final int MAX_TOKEN_BYTES = 64 * 1024;

  /** Largest CA file read. */
  static final int MAX_CA_BYTES = 1024 * 1024;

  private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");

  @Option(
      names = "--api",
      paramLabel = "<url>",
      description =
          "Call the OVA at this base URL, ending in / (else OVA_API_URL); https, or http for"
              + " localhost.")
  @Nullable String api;

  @Option(
      names = "--token-file",
      paramLabel = "<file>",
      description = "Read the gateway token from this file (else OVA_API_TOKEN_FILE).")
  @Nullable Path tokenFile;

  @Option(
      names = "--ca-file",
      paramLabel = "<file>",
      description = "Also trust the PEM CA certificates in this file (else OVA_API_CA_FILE).")
  @Nullable Path caFile;

  /**
   * The checked connection.
   *
   * @param base the OVA's base URL, ending in {@code /}
   * @param token the token, without a trailing line break
   * @param ssl the TLS context with the extra CAs; {@code null} for the default
   */
  record Connection(URI base, String token, @Nullable SSLContext ssl) {
    @Override
    public String toString() {
      // never the token
      return "Connection[" + base + "]";
    }
  }

  /**
   * Checks the options and their variables.
   *
   * @param environment the environment
   * @return the connection
   * @throws UsageException naming the option or variable that is missing or unusable
   */
  Connection connection(Map<String, String> environment) {
    URI base = base(environment);
    String token = token(environment);
    SSLContext ssl = ssl(environment);
    return new Connection(base, token, ssl);
  }

  private URI base(Map<String, String> environment) {
    String name = "--api";
    String value = api;
    if (value == null) {
      name = API_URL;
      value = blankToNull(environment.get(API_URL));
    }
    if (value == null) {
      throw new UsageException("the OVA's URL is missing: pass --api or set " + API_URL);
    }
    URI uri;
    try {
      uri = new URI(value);
    } catch (URISyntaxException e) {
      throw new UsageException(name + " is not a URL");
    }
    String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
    if (!uri.isAbsolute() || uri.isOpaque() || uri.getHost() == null) {
      throw new UsageException(name + " must be an absolute URL, e.g. https://ova.example/");
    }
    if (uri.getRawUserInfo() != null) {
      throw new UsageException(name + " must not contain user information");
    }
    if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
      throw new UsageException(name + " must not have a query or fragment");
    }
    if (uri.getRawPath() == null || !uri.getRawPath().endsWith("/")) {
      throw new UsageException(name + " must end in /");
    }
    if (scheme.equals("http")) {
      if (!loopback(uri.getHost())) {
        throw new UsageException(name + " must use https; http only for localhost");
      }
    } else if (!scheme.equals("https")) {
      throw new UsageException(name + " must use https; http only for localhost");
    }
    return uri;
  }

  /** {@code localhost} or a loopback address literal; never a DNS lookup. */
  static boolean loopback(String host) {
    String h = host.toLowerCase(Locale.ROOT);
    if (h.equals("localhost")) {
      return true;
    }
    if (h.startsWith("[") && h.endsWith("]")) {
      h = h.substring(1, h.length() - 1);
    } else if (!IPV4.matcher(h).matches()) {
      return false;
    }
    try {
      // a literal: no lookup
      return InetAddress.getByName(h).isLoopbackAddress();
    } catch (UnknownHostException e) {
      return false;
    }
  }

  private String token(Map<String, String> environment) {
    Path file = setting(tokenFile, environment, TOKEN_FILE);
    if (file == null) {
      throw new UsageException("the token file is missing: pass --token-file or set " + TOKEN_FILE);
    }
    String label = (tokenFile != null ? "--token-file " : TOKEN_FILE + " ") + file;
    byte[] bytes = read(file, label, MAX_TOKEN_BYTES);
    if (bytes.length > MAX_TOKEN_BYTES) {
      throw new UsageException(label + ": too large for a token");
    }
    String token = new String(bytes, StandardCharsets.UTF_8);
    if (token.endsWith("\r\n")) {
      token = token.substring(0, token.length() - 2);
    } else if (token.endsWith("\n")) {
      token = token.substring(0, token.length() - 1);
    }
    if (token.isEmpty()) {
      throw new UsageException(label + ": empty");
    }
    for (int i = 0; i < token.length(); i++) {
      char c = token.charAt(i);
      if (c < 0x21 || c > 0x7e) {
        throw new UsageException(label + ": holds characters a token cannot have");
      }
    }
    return token;
  }

  private @Nullable SSLContext ssl(Map<String, String> environment) {
    Path file = setting(caFile, environment, CA_FILE);
    if (file == null) {
      return null;
    }
    String label = (caFile != null ? "--ca-file " : CA_FILE + " ") + file;
    byte[] bytes = read(file, label, MAX_CA_BYTES);
    if (bytes.length > MAX_CA_BYTES) {
      throw new UsageException(label + ": too large");
    }
    List<X509Certificate> extra = new ArrayList<>();
    try {
      Collection<? extends Certificate> certificates =
          CertificateFactory.getInstance("X.509")
              .generateCertificates(new java.io.ByteArrayInputStream(bytes));
      for (Certificate certificate : certificates) {
        if (certificate instanceof X509Certificate x509) {
          extra.add(x509);
        }
      }
    } catch (CertificateException e) {
      throw new UsageException(label + ": holds no PEM certificate");
    }
    if (extra.isEmpty()) {
      throw new UsageException(label + ": holds no PEM certificate");
    }
    try {
      return context(extra);
    } catch (GeneralSecurityException | IOException e) {
      throw new UsageException(label + ": cannot be used as a trust store");
    }
  }

  /** The default trust anchors plus the extra certificates. */
  private static SSLContext context(List<X509Certificate> extra)
      throws GeneralSecurityException, IOException {
    TrustManagerFactory defaults =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    defaults.init((KeyStore) null);
    KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
    store.load(null, null);
    int n = 0;
    for (TrustManager manager : defaults.getTrustManagers()) {
      if (manager instanceof X509TrustManager x509) {
        for (X509Certificate certificate : x509.getAcceptedIssuers()) {
          store.setCertificateEntry("default-" + n++, certificate);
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
    return context;
  }

  private static @Nullable Path setting(
      @Nullable Path option, Map<String, String> environment, String variable) {
    if (option != null) {
      return option;
    }
    String value = blankToNull(environment.get(variable));
    if (value == null) {
      return null;
    }
    try {
      return Path.of(value);
    } catch (InvalidPathException e) {
      throw new UsageException(variable + ": not a usable path");
    }
  }

  private static @Nullable String blankToNull(@Nullable String value) {
    return value == null || value.isBlank() ? null : value;
  }

  /** Reads at most {@code limit + 1} bytes of a file. */
  private static byte[] read(Path file, String label, int limit) {
    if (!Files.isRegularFile(file)) {
      throw new UsageException(label + ": not a readable file");
    }
    try (InputStream in = Files.newInputStream(file)) {
      return in.readNBytes(limit + 1);
    } catch (IOException | SecurityException e) {
      throw new UsageException(label + ": cannot be read");
    }
  }
}
