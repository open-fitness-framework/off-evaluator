package org.openfitnessframework.off.evaluator.fetch;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * A URL the fetcher may be asked for, checked against the {@link FetchRules}. Only two kinds exist:
 * a configured base (the OFC, a mirror, an {@code id} prefix), from which artifact addresses are
 * built, and an artifact {@code id} under a configured prefix. No location is ever built from the
 * content of an answer.
 */
public final class FetchLocation {

  private static final String ARTIFACTS = "artifacts/sha256/";

  private final URI uri;
  private final String text;

  private FetchLocation(URI uri, String text) {
    this.uri = uri;
    this.text = text;
  }

  /**
   * Checks a configured base URL: absolute, ending in {@code /}, without user information, query or
   * fragment, {@code https}, or {@code http} only for an allowlisted host. A path prefix is
   * allowed.
   *
   * @param value the URL as configured
   * @param rules the fetch rules
   * @return the base
   * @throws IllegalArgumentException with what is wrong (never the URL itself)
   */
  public static FetchLocation base(String value, FetchRules rules) {
    String text = value.strip();
    URI uri;
    try {
      uri = new URI(text);
    } catch (URISyntaxException e) {
      throw new IllegalArgumentException("not a valid URL");
    }
    Optional<String> problem = rules.urlProblem(uri);
    if (problem.isPresent()) {
      throw new IllegalArgumentException(problem.get());
    }
    if (uri.getRawQuery() != null) {
      throw new IllegalArgumentException("the URL must not have a query");
    }
    if (uri.getRawFragment() != null) {
      throw new IllegalArgumentException("the URL must not have a fragment");
    }
    if (uri.getRawPath() == null || !uri.getRawPath().endsWith("/") || !text.endsWith("/")) {
      throw new IllegalArgumentException("the URL must end with /");
    }
    return new FetchLocation(uri, text);
  }

  /**
   * The readiness address of an OFC under this base: {@code <base>readyz}, keeping a path prefix.
   *
   * @return the location
   */
  public FetchLocation readyz() {
    String address = text + "readyz";
    return new FetchLocation(URI.create(address), address);
  }

  /**
   * The address of an artifact under this base: {@code <base>artifacts/sha256/<hex>}.
   *
   * @param hex the SHA-256 of the artifact, lower-case hex
   * @return the location
   * @throws IllegalArgumentException if {@code hex} is not 64 lower-case hex digits
   */
  public FetchLocation artifact(String hex) {
    if (hex.length() != 64
        || !hex.chars().allMatch(c -> (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
      throw new IllegalArgumentException("not a SHA-256 in lower-case hex");
    }
    String address = text + ARTIFACTS + hex;
    return new FetchLocation(URI.create(address), address);
  }

  /**
   * The location of an artifact {@code id} under this prefix: the {@code id} must start with the
   * prefix as configured, compared as exact text; it is fetched without its fragment, a query
   * string is kept.
   *
   * @param id the artifact's {@code id}
   * @param rules the fetch rules
   * @return the location; empty if the {@code id} does not start with this prefix
   * @throws IllegalArgumentException if it starts with the prefix but cannot be fetched (not a
   *     valid URL)
   */
  public Optional<FetchLocation> under(String id, FetchRules rules) {
    if (!id.startsWith(text)) {
      return Optional.empty();
    }
    int hash = id.indexOf('#');
    String address = hash >= 0 ? id.substring(0, hash) : id;
    URI target;
    try {
      target = new URI(address);
    } catch (URISyntaxException e) {
      throw new IllegalArgumentException("not a valid URL");
    }
    // the prefix ends in "/" after its authority, so scheme, host and port are the prefix's own
    if (rules.urlProblem(target).isPresent()) {
      throw new IllegalArgumentException("the URL cannot be fetched");
    }
    return Optional.of(new FetchLocation(target, address));
  }

  /**
   * The scheme, lower case.
   *
   * @return {@code https} or {@code http}
   */
  public String scheme() {
    return uri.getScheme().toLowerCase(Locale.ROOT);
  }

  /**
   * The host, lower case, IPv6 literals without brackets.
   *
   * @return the host
   */
  public String host() {
    return FetchRules.normalise(Objects.requireNonNull(uri.getHost()));
  }

  /**
   * The path, without query string and fragment; for the log.
   *
   * @return the raw path
   */
  public String path() {
    String path = uri.getRawPath();
    return path == null || path.isEmpty() ? "/" : path;
  }

  URI uri() {
    return uri;
  }

  @Override
  public boolean equals(Object o) {
    return o instanceof FetchLocation other && text.equals(other.text);
  }

  @Override
  public int hashCode() {
    return text.hashCode();
  }

  @Override
  public String toString() {
    // never the query string
    return scheme() + "://" + host() + path();
  }
}
