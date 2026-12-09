package org.openfitnessframework.off.evaluator.e2e;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

/**
 * The test gateway of the E2E tests: an ES256 and an RS256 key generated when the tests start,
 * their public JWKS served over http on the CI runner, and tokens signed with them. The OVA in
 * {@code deploy/compose.test.yml} reaches it as {@code http://e2e-gateway.test:18443/jwks.json}
 * through Docker's {@code host-gateway}. No key or token is committed.
 */
final class E2eGateway {

  /** {@code OVA_GATEWAY_ISSUER} in {@code deploy/compose.test.yml}. */
  static final String ISSUER = "https://gateway.test";

  /** {@code OVA_GATEWAY_AUDIENCE} in {@code deploy/compose.test.yml}. */
  static final String AUDIENCE = "off-evaluator";

  static final String EC_KID = "e2e-ec-1";
  static final String RSA_KID = "e2e-rsa-1";

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static @Nullable E2eGateway instance;

  private final ECKey ecKey;
  private final RSAKey rsaKey;

  private E2eGateway() {
    try {
      ecKey = new ECKeyGenerator(Curve.P_256).keyID(EC_KID).generate();
      rsaKey = new RSAKeyGenerator(2048).keyID(RSA_KID).generate();
    } catch (JOSEException e) {
      throw new IllegalStateException(e);
    }
    byte[] jwks =
        new JWKSet(List.<JWK>of(ecKey.toPublicJWK(), rsaKey.toPublicJWK()))
            .toString(true)
            .getBytes(StandardCharsets.UTF_8);
    String bind = Objects.requireNonNullElse(System.getenv("E2E_GATEWAY_BIND"), "0.0.0.0");
    int port =
        Integer.parseInt(Objects.requireNonNullElse(System.getenv("E2E_GATEWAY_PORT"), "18443"));
    try {
      HttpServer server = HttpServer.create(new InetSocketAddress(bind, port), 0);
      server.createContext(
          "/jwks.json",
          exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, jwks.length);
            exchange.getResponseBody().write(jwks);
            exchange.close();
          });
      server.start();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** The gateway, started on first use and kept for the whole test run. */
  static synchronized E2eGateway get() {
    if (instance == null) {
      instance = new E2eGateway();
    }
    return instance;
  }

  /** Claims valid for an hour; {@code roles} {@code null} leaves the role claim out. */
  static Map<String, Object> claims(String sub, String org, @Nullable Object roles) {
    Instant now = Instant.now();
    Map<String, Object> claims = new LinkedHashMap<>();
    claims.put("iss", ISSUER);
    claims.put("aud", AUDIENCE);
    claims.put("sub", sub);
    claims.put("org", org);
    if (roles != null) {
      claims.put("roles", roles);
    }
    claims.put("iat", now.getEpochSecond());
    claims.put("exp", now.getEpochSecond() + 3600);
    return claims;
  }

  String es256(Map<String, Object> claims) {
    return sign(new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(EC_KID).build(), claims, ecKey);
  }

  String rs256(Map<String, Object> claims) {
    return sign(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(RSA_KID).build(), claims, rsaKey);
  }

  private static String sign(JWSHeader header, Map<String, Object> claims, JWK key) {
    try {
      JWSObject jws = new JWSObject(header, new Payload(JSON.writeValueAsString(claims)));
      jws.sign(key instanceof ECKey ec ? new ECDSASigner(ec) : new RSASSASigner((RSAKey) key));
      return jws.serialize();
    } catch (JOSEException e) {
      throw new IllegalStateException(e);
    }
  }
}
