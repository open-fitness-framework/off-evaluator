package org.openfitnessframework.off.evaluator.fetch;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;

/**
 * The settings of the fetcher: the host allowlist ({@code OVA_FETCH_ALLOWED_HOSTS}) and the extra
 * CA certificates ({@code OVA_FETCH_CA_FILE}). The allowlist does not limit which public {@code
 * https} hosts may be fetched; it only admits {@code http} and non-public addresses.
 */
public final class FetchRules {

  private final Set<String> allowedHosts;
  private final List<X509Certificate> extraCertificates;

  private FetchRules(Set<String> allowedHosts, List<X509Certificate> extraCertificates) {
    this.allowedHosts = Set.copyOf(allowedHosts);
    this.extraCertificates = List.copyOf(extraCertificates);
  }

  /**
   * Creates the rules.
   *
   * @param allowedHosts host names or IP literals (IPv6 without brackets), compared without case
   * @param extraCertificates CA certificates trusted for {@code https} besides the JDK's
   * @return the rules
   */
  public static FetchRules of(
      Collection<String> allowedHosts, List<X509Certificate> extraCertificates) {
    Set<String> hosts = new TreeSet<>();
    for (String host : allowedHosts) {
      String normal = normalise(host);
      if (!normal.isEmpty()) {
        hosts.add(normal);
      }
    }
    return new FetchRules(hosts, extraCertificates);
  }

  /**
   * Rules without allowlisted hosts and without extra certificates.
   *
   * @return the rules
   */
  public static FetchRules defaults() {
    return new FetchRules(Set.of(), List.of());
  }

  /**
   * Reads a comma-separated list of hosts, as in {@code OVA_FETCH_ALLOWED_HOSTS}.
   *
   * @param value the list; {@code null} or blank for none
   * @return the hosts; empty entries are ignored
   */
  public static List<String> parseHostList(@Nullable String value) {
    List<String> hosts = new ArrayList<>();
    if (value != null) {
      for (String part : value.split(",", -1)) {
        String host = normalise(part);
        if (!host.isEmpty()) {
          hosts.add(host);
        }
      }
    }
    return hosts;
  }

  /**
   * Reads the CA certificates of a PEM file.
   *
   * @param file the file
   * @return the certificates, at least one
   * @throws IllegalArgumentException if the file cannot be read or holds no certificate
   */
  public static List<X509Certificate> readCertificates(Path file) {
    byte[] bytes;
    try {
      bytes = Files.readAllBytes(file);
    } catch (IOException | RuntimeException e) {
      throw new IllegalArgumentException("the file cannot be read");
    }
    List<X509Certificate> certificates = new ArrayList<>();
    try {
      for (var certificate :
          CertificateFactory.getInstance("X.509")
              .generateCertificates(new ByteArrayInputStream(bytes))) {
        certificates.add((X509Certificate) certificate);
      }
    } catch (CertificateException | RuntimeException e) {
      throw new IllegalArgumentException("the file holds no valid PEM certificate");
    }
    if (certificates.isEmpty()) {
      throw new IllegalArgumentException("the file holds no certificate");
    }
    return certificates;
  }

  /**
   * Tells whether a host is on the allowlist.
   *
   * @param host the host, as in a URL (IPv6 literals with or without brackets)
   * @return {@code true} if listed
   */
  public boolean isAllowlisted(String host) {
    return allowedHosts.contains(normalise(host));
  }

  /**
   * Returns the allowlisted hosts.
   *
   * @return the hosts, lower case
   */
  public Set<String> allowedHosts() {
    return allowedHosts;
  }

  /**
   * Returns the extra CA certificates.
   *
   * @return the certificates
   */
  public List<X509Certificate> extraCertificates() {
    return extraCertificates;
  }

  /**
   * Checks a URL against the rules: absolute, {@code https}, or {@code http} for an allowlisted
   * host, with a host and without user information.
   *
   * @param url the URL
   * @return what is wrong with it, empty if it may be fetched
   */
  public Optional<String> urlProblem(URI url) {
    if (!url.isAbsolute() || url.isOpaque()) {
      return Optional.of("the URL must be absolute");
    }
    String scheme = url.getScheme().toLowerCase(Locale.ROOT);
    if (!scheme.equals("https") && !scheme.equals("http")) {
      return Optional.of("the URL must use https or http");
    }
    String host = url.getHost();
    if (host == null || host.isEmpty()) {
      return Optional.of("the URL must name a host");
    }
    if (url.getRawUserInfo() != null) {
      return Optional.of("the URL must not contain user information");
    }
    if (scheme.equals("http") && !isAllowlisted(host)) {
      return Optional.of("http is only allowed for hosts on OVA_FETCH_ALLOWED_HOSTS");
    }
    return Optional.empty();
  }

  static String normalise(String host) {
    String h = host.strip().toLowerCase(Locale.ROOT);
    if (h.startsWith("[") && h.endsWith("]")) {
      h = h.substring(1, h.length() - 1);
    }
    return h;
  }
}
