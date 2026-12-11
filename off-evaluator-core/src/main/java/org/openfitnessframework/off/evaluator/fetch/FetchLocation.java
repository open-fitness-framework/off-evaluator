package org.openfitnessframework.off.evaluator.fetch;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * A URL the fetcher may be asked for, checked against the {@link FetchRules}. Only these kinds
 * exist: a configured base (the OFC, a mirror, an {@code id} prefix), from which artifact and
 * directory addresses are built, an artifact {@code id} under a configured prefix, and a URL that
 * an administrator named in a policy draft (PROJ-8). No location is ever built from the content of
 * an answer.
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

  /** Why a URL named by a caller cannot be fetched (PROJ-8, AC-6). */
  public enum NamedProblem {
    /** Not an absolute URL with a host. */
    NOT_ABSOLUTE,
    /**
     * User information, a scheme other than {@code https}, or {@code http} for a host not listed.
     */
    NOT_ALLOWED
  }

  /**
   * Checks a URL that a caller named, e.g. the JWKS URL of an issuer in a policy draft.
   *
   * @param url the URL as given
   * @param rules the fetch rules
   * @return what is wrong with it, empty if it may be fetched
   */
  public static Optional<NamedProblem> namedProblem(String url, FetchRules rules) {
    URI uri = parse(withoutFragment(url));
    if (uri == null
        || !uri.isAbsolute()
        || uri.isOpaque()
        || uri.getHost() == null
        || uri.getHost().isEmpty()) {
      return Optional.of(NamedProblem.NOT_ABSOLUTE);
    }
    return rules.urlProblem(uri).isPresent()
        ? Optional.of(NamedProblem.NOT_ALLOWED)
        : Optional.empty();
  }

  /**
   * The location of a URL that a caller named, fetched without its fragment; a query string is
   * kept. Never used for a URL taken from an answer.
   *
   * @param url the URL as given
   * @param rules the fetch rules
   * @return the location
   * @throws IllegalArgumentException if {@link #namedProblem} finds a problem
   */
  public static FetchLocation named(String url, FetchRules rules) {
    Optional<NamedProblem> problem = namedProblem(url, rules);
    if (problem.isPresent()) {
      throw new IllegalArgumentException("the URL cannot be fetched: " + problem.get());
    }
    String address = withoutFragment(url);
    return new FetchLocation(Objects.requireNonNull(parse(address)), address);
  }

  /**
   * The issuer directory entry of an issuer under this OFC base: {@code
   * <base>v1/issuers?issuer=<issuer, percent-encoded as UTF-8>} (PROJ-8, AC-9).
   *
   * @param issuer the issuer URI, exactly as in the request
   * @return the location
   */
  public FetchLocation issuers(String issuer) {
    String address = text + "v1/issuers?issuer=" + percentEncode(issuer);
    return new FetchLocation(URI.create(address), address);
  }

  /**
   * A page of the OFC's profile search by purpose under this base: {@code
   * <base>v1/profiles?purpose=<purpose>}, followed by {@code &cursor=<cursor>} for a following page
   * (PROJ-11, AC-11). Every value is percent-encoded as UTF-8; the cursor is only ever a query
   * value under the configured base, never an address taken from an answer.
   *
   * @param purpose the purpose URI, exactly as in the build
   * @param cursor the cursor of the previous page's {@code next}, {@code null} for the first page
   * @return the location
   */
  public FetchLocation profiles(String purpose, @Nullable String cursor) {
    String address = text + "v1/profiles?purpose=" + percentEncode(purpose) + cursor(cursor);
    return new FetchLocation(URI.create(address), address);
  }

  /**
   * A page of the OFC's report search by asset under this base: {@code
   * <base>v1/reports?assetId=<assetId>&withdrawn=include&limit=1000}, followed by {@code
   * &cursor=<cursor>} for a following page (PROJ-11, AC-13). Every value is percent-encoded.
   *
   * @param assetId the subject's {@code assetId}
   * @param cursor the cursor of the previous page's {@code next}, {@code null} for the first page
   * @return the location
   */
  public FetchLocation reports(String assetId, @Nullable String cursor) {
    String address =
        text
            + "v1/reports?assetId="
            + percentEncode(assetId)
            + "&withdrawn=include&limit=1000"
            + cursor(cursor);
    return new FetchLocation(URI.create(address), address);
  }

  private static String cursor(@Nullable String cursor) {
    return cursor == null ? "" : "&cursor=" + percentEncode(cursor);
  }

  /**
   * The id of an artifact the OFC lists with an {@code href} (PROJ-11, AC-15): an absolute {@code
   * href} as it is; a root-relative one ({@code /…}, not {@code //…}) appended to this base without
   * its leading {@code /}, so that a path prefix of the base is kept. Never fetched by the builder.
   *
   * @param href the listed {@code href}
   * @return the absolute URL; empty if the {@code href} does not become one (EC-9)
   */
  public Optional<String> listed(String href) {
    String candidate;
    if (href.startsWith("/") && !href.startsWith("//")) {
      candidate = text + href.substring(1);
    } else {
      candidate = href;
    }
    URI uri = parse(candidate);
    if (uri == null
        || !uri.isAbsolute()
        || uri.isOpaque()
        || uri.getHost() == null
        || uri.getHost().isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(candidate);
  }

  private static String withoutFragment(String url) {
    int hash = url.indexOf('#');
    return hash >= 0 ? url.substring(0, hash) : url;
  }

  private static @Nullable URI parse(String text) {
    try {
      return new URI(text);
    } catch (URISyntaxException e) {
      return null;
    }
  }

  /** Percent-encodes every byte of the UTF-8 form except the unreserved characters of RFC 3986. */
  static String percentEncode(String value) {
    StringBuilder out = new StringBuilder();
    for (byte b : value.getBytes(StandardCharsets.UTF_8)) {
      int c = b & 0xff;
      if ((c >= 'A' && c <= 'Z')
          || (c >= 'a' && c <= 'z')
          || (c >= '0' && c <= '9')
          || c == '-'
          || c == '.'
          || c == '_'
          || c == '~') {
        out.append((char) c);
      } else {
        out.append('%').append(Character.toUpperCase(Character.forDigit(c >> 4, 16)));
        out.append(Character.toUpperCase(Character.forDigit(c & 0xf, 16)));
      }
    }
    return out.toString();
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
