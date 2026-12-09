package org.openfitnessframework.off.evaluator.server.config;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.cert.X509Certificate;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;

/**
 * Reads the fetcher's settings: {@code OVA_FETCH_ALLOWED_HOSTS} (comma-separated host names or IP
 * literals that may be fetched over {@code http} or at non-public addresses) and {@code
 * OVA_FETCH_CA_FILE} (a PEM file with extra CA certificates for every {@code https} fetch).
 */
public final class FetchConfiguration {

  /** Hosts that may be fetched over {@code http} or at non-public addresses. */
  public static final String ALLOWED_HOSTS = "OVA_FETCH_ALLOWED_HOSTS";

  /** PEM file with extra CA certificates. */
  public static final String CA_FILE = "OVA_FETCH_CA_FILE";

  private FetchConfiguration() {}

  /**
   * Builds the rules from the given environment.
   *
   * @param environment environment variables
   * @return the rules
   * @throws ConfigurationException if the CA file cannot be read or holds no certificate
   */
  public static FetchRules fromEnvironment(Map<String, String> environment) {
    List<String> hosts = FetchRules.parseHostList(environment.get(ALLOWED_HOSTS));
    @Nullable String caFile = environment.get(CA_FILE);
    List<X509Certificate> certificates = List.of();
    if (caFile != null && !caFile.isBlank()) {
      try {
        certificates = FetchRules.readCertificates(Path.of(caFile.strip()));
      } catch (IllegalArgumentException e) {
        throw new ConfigurationException(CA_FILE + ": " + caFile.strip() + ": " + messageOf(e));
      }
    }
    return FetchRules.of(hosts, certificates);
  }

  private static String messageOf(RuntimeException e) {
    return e instanceof InvalidPathException ? "not a valid path" : String.valueOf(e.getMessage());
  }
}
