package org.openfitnessframework.off.evaluator.server.gateway;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Signature;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonNumber;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.evaluator.policy.StoreInput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Checks gateway tokens (AC-3 to AC-6): a compact JWS with {@code ES256} or {@code RS256} and a
 * {@code kid}, a header of at most 8 KiB without {@code crit}, {@code jku}, {@code jwk}, {@code
 * x5u} or {@code x5c}, a key from the gateway JWKS, then {@code iss}, {@code aud}, {@code
 * exp}/{@code nbf} with 60 s tolerance, {@code sub}, the organisation and the roles. Only these
 * claims are read. The failed check is logged; the token and claim values other than {@code sub}
 * never are.
 */
public final class TokenVerifier {

  /** Largest decoded JWS header. */
  static final int MAX_HEADER_BYTES = 8 * 1024;

  /** Clock tolerance for {@code exp} and {@code nbf}, in seconds. */
  static final long LEEWAY_SECONDS = 60;

  /** Header members that make a token refused. */
  static final Set<String> FORBIDDEN_HEADER_MEMBERS = Set.of("crit", "jku", "jwk", "x5u", "x5c");

  private static final Logger LOG = LoggerFactory.getLogger(TokenVerifier.class);

  private final GatewaySettings settings;
  private final GatewayKeys keys;
  private final Clock clock;

  /**
   * Creates the verifier.
   *
   * @param settings the gateway settings
   * @param keys the gateway JWKS cache
   * @param clock the clock for {@code exp} and {@code nbf}
   */
  public TokenVerifier(GatewaySettings settings, GatewayKeys keys, Clock clock) {
    this.settings = Objects.requireNonNull(settings, "settings");
    this.keys = Objects.requireNonNull(keys, "keys");
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  /**
   * Checks the {@code Authorization} header of a request.
   *
   * @param authorization the header, {@code null} if absent
   * @return the caller, a refusal, or that the keys are unavailable
   */
  public Authentication authenticate(@org.jspecify.annotations.Nullable String authorization) {
    Authentication result = check(authorization);
    switch (result) {
      case Authentication.Refused refused ->
          LOG.atInfo()
              .setMessage("gateway.token.refused")
              .addKeyValue("check", refused.check())
              .log();
      case Authentication.KeysUnavailable unavailable ->
          LOG.atWarn().setMessage("gateway.token.unchecked").log();
      case Authentication.Authenticated authenticated -> {
        // nothing to log
      }
    }
    return result;
  }

  private Authentication check(@org.jspecify.annotations.Nullable String authorization) {
    if (authorization == null || authorization.isBlank()) {
      return refused("no token");
    }
    String value = authorization.strip();
    int space = value.indexOf(' ');
    if (space < 0 || !value.substring(0, space).toLowerCase(Locale.ROOT).equals("bearer")) {
      return refused("not a bearer token");
    }
    String token = value.substring(space + 1).strip();
    String[] parts = token.split("\\.", -1);
    if (parts.length != 3 || parts[0].isEmpty() || parts[1].isEmpty() || parts[2].isEmpty()) {
      return refused("not a compact JWS");
    }
    if (parts[0].length() > (MAX_HEADER_BYTES + 2) / 3 * 4) {
      return refused("header larger than 8 KiB");
    }
    Optional<byte[]> headerBytes = Base64Url.decode(parts[0]);
    Optional<byte[]> claimBytes = Base64Url.decode(parts[1]);
    Optional<byte[]> signature = Base64Url.decode(parts[2]);
    if (headerBytes.isEmpty() || claimBytes.isEmpty() || signature.isEmpty()) {
      return refused("not base64url");
    }
    if (headerBytes.get().length > MAX_HEADER_BYTES) {
      return refused("header larger than 8 KiB");
    }
    Optional<JsonObject> header = object(headerBytes.get());
    if (header.isEmpty()) {
      return refused("header is not a JSON object");
    }
    for (String member : FORBIDDEN_HEADER_MEMBERS) {
      if (header.get().members().containsKey(member)) {
        return refused("header member " + member + " not allowed");
      }
    }
    Optional<Algorithm> algorithm = string(header.get(), "alg").flatMap(Algorithm::fromName);
    if (algorithm.isEmpty()) {
      return refused("alg not ES256 or RS256");
    }
    Optional<String> kid = string(header.get(), "kid").filter(k -> !k.isEmpty());
    if (kid.isEmpty()) {
      return refused("no kid");
    }
    Optional<JsonObject> claims = object(claimBytes.get());
    if (claims.isEmpty()) {
      return refused("claims are not a JSON object");
    }

    GatewayKey key;
    switch (keys.lookup(kid.get(), algorithm.get())) {
      case GatewayKeys.Found found -> key = found.key();
      case GatewayKeys.Unknown unknown -> {
        return refused("unknown kid");
      }
      case GatewayKeys.Unavailable unavailable -> {
        return new Authentication.KeysUnavailable();
      }
    }
    if (!verifies(key, parts[0] + "." + parts[1], signature.get())) {
      return refused("signature does not verify");
    }
    return claims(claims.get());
  }

  private Authentication claims(JsonObject claims) {
    if (!string(claims, "iss").map(settings.issuer()::equals).orElse(false)) {
      return refused("iss");
    }
    if (!audienceMatches(claims.get("aud").orElse(null))) {
      return refused("aud");
    }
    BigDecimal now = seconds(clock.instant());
    Optional<BigDecimal> exp = number(claims, "exp");
    if (exp.isEmpty()) {
      return refused("no exp");
    }
    if (now.compareTo(exp.get().add(BigDecimal.valueOf(LEEWAY_SECONDS))) >= 0) {
      return refused("expired");
    }
    if (claims.members().containsKey("nbf")) {
      Optional<BigDecimal> nbf = number(claims, "nbf");
      if (nbf.isEmpty()) {
        return refused("nbf is not a number");
      }
      if (now.compareTo(nbf.get().subtract(BigDecimal.valueOf(LEEWAY_SECONDS))) < 0) {
        return refused("not yet valid");
      }
    }
    Optional<String> sub = string(claims, "sub");
    if (sub.isEmpty() || StoreInput.subProblem(sub.get()).isPresent()) {
      return refused("sub");
    }
    Optional<String> organisation = string(claims, settings.organisationClaim());
    if (organisation.isEmpty() || StoreInput.organisationProblem(organisation.get()).isPresent()) {
      return refused("organisation claim");
    }
    JsonValue roles = claims.get(settings.roleClaim()).orElse(null);
    return new Authentication.Authenticated(
        new Caller(
            sub.get(),
            organisation.get(),
            Roles.holds(roles, settings.evaluateRole()),
            Roles.holds(roles, settings.policyAdminRole())));
  }

  private boolean audienceMatches(@org.jspecify.annotations.Nullable JsonValue aud) {
    if (aud instanceof JsonString s) {
      return s.value().equals(settings.audience());
    }
    if (aud instanceof JsonArray array) {
      return array.elements().stream()
          .anyMatch(e -> e instanceof JsonString s && s.value().equals(settings.audience()));
    }
    return false;
  }

  static boolean verifies(GatewayKey key, String signingInput, byte[] signature) {
    if (key.algorithm() == Algorithm.ES256 && signature.length != 64) {
      return false;
    }
    try {
      Signature verifier = Signature.getInstance(key.algorithm().jcaName());
      verifier.initVerify(key.key());
      verifier.update(signingInput.getBytes(StandardCharsets.US_ASCII));
      return verifier.verify(signature);
    } catch (GeneralSecurityException | IllegalArgumentException e) {
      return false;
    }
  }

  private static Authentication refused(String check) {
    return new Authentication.Refused(check);
  }

  private static Optional<JsonObject> object(byte[] bytes) {
    Validation<JsonValue> parsed = OffJson.parse(bytes);
    return parsed.isValid() && parsed.value() instanceof JsonObject o
        ? Optional.of(o)
        : Optional.empty();
  }

  private static Optional<String> string(JsonObject object, String member) {
    return object
        .get(member)
        .filter(JsonString.class::isInstance)
        .map(v -> ((JsonString) v).value());
  }

  private static Optional<BigDecimal> number(JsonObject object, String member) {
    return object
        .get(member)
        .filter(JsonNumber.class::isInstance)
        .map(v -> ((JsonNumber) v).bigDecimalValue());
  }

  /** The instant as seconds since the epoch, with milliseconds. */
  static BigDecimal seconds(Instant instant) {
    return BigDecimal.valueOf(instant.toEpochMilli()).movePointLeft(3);
  }
}
