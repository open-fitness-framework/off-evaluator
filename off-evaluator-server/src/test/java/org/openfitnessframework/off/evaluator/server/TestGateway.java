package org.openfitnessframework.off.evaluator.server;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;
import tools.jackson.databind.json.JsonMapper;

/**
 * A stand-in for the OFF gateway: ES256 and RS256 keys generated at test time, their public JWKS
 * served over http on 127.0.0.1, and tokens signed with them. Nothing is committed.
 */
public final class TestGateway implements AutoCloseable {

  public static final String ISSUER = "https://gateway.test";
  public static final String AUDIENCE = "off-evaluator";
  public static final String EC_KID = "ec-1";
  public static final String RSA_KID = "rsa-1";

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final ECKey ecKey;
  private final RSAKey rsaKey;
  private final HttpServer server;
  private final AtomicReference<byte[]> jwks = new AtomicReference<>();
  private final AtomicInteger status = new AtomicInteger(200);
  private final AtomicInteger fetches = new AtomicInteger();

  public TestGateway() {
    try {
      ecKey = new ECKeyGenerator(Curve.P_256).keyID(EC_KID).generate();
      rsaKey = new RSAKeyGenerator(2048).keyID(RSA_KID).generate();
      server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    } catch (JOSEException e) {
      throw new IllegalStateException(e);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    publish(List.of(ecKey, rsaKey));
    server.createContext(
        "/jwks.json",
        exchange -> {
          fetches.incrementAndGet();
          byte[] body = jwks.get();
          int code = status.get();
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          if (code >= 300 && code < 400) {
            exchange.getResponseHeaders().add("Location", "http://127.0.0.1:1/elsewhere");
          }
          exchange.sendResponseHeaders(code, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    server.start();
  }

  /** Serves the public halves of the given keys. */
  public void publish(List<? extends com.nimbusds.jose.jwk.JWK> keys) {
    jwks.set(
        new JWKSet(keys.stream().map(k -> k.toPublicJWK()).toList())
            .toString(true)
            .getBytes(StandardCharsets.UTF_8));
  }

  /** Serves these bytes as the JWKS. */
  public void serve(String body) {
    jwks.set(body.getBytes(StandardCharsets.UTF_8));
  }

  /** Answers with this status from now on. */
  public void answerWith(int code) {
    status.set(code);
  }

  public int fetches() {
    return fetches.get();
  }

  public URI jwksUrl() {
    return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/jwks.json");
  }

  public ECKey ecKey() {
    return ecKey;
  }

  public RSAKey rsaKey() {
    return rsaKey;
  }

  /** Valid claims for the given organisation and roles, valid for an hour from {@code now}. */
  public static Map<String, Object> claims(
      Instant now, String sub, String org, @org.jspecify.annotations.Nullable Object roles) {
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

  /** An ES256 token with the given claims. */
  public String es256(Map<String, Object> claims) {
    return sign(new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(EC_KID).build(), claims, ecKey);
  }

  /** An RS256 token with the given claims. */
  public String rs256(Map<String, Object> claims) {
    return sign(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(RSA_KID).build(), claims, rsaKey);
  }

  /** An ES256 token with a header changed by {@code header}. */
  public String es256(Map<String, Object> claims, UnaryOperator<JWSHeader.Builder> header) {
    return sign(
        header.apply(new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(EC_KID)).build(),
        claims,
        ecKey);
  }

  /** Signs with any key. */
  public static String sign(
      JWSHeader header, Map<String, Object> claims, com.nimbusds.jose.jwk.JWK key) {
    try {
      JWSSigner signer =
          key instanceof ECKey ec ? new ECDSASigner(ec) : new RSASSASigner((RSAKey) key);
      JWSObject jws = new JWSObject(header, new Payload(JSON.writeValueAsString(claims)));
      jws.sign(signer);
      return jws.serialize();
    } catch (JOSEException e) {
      throw new IllegalStateException(e);
    }
  }

  @Override
  public void close() {
    server.stop(0);
  }
}
