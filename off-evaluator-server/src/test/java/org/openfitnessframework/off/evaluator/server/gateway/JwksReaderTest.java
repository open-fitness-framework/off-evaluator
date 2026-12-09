package org.openfitnessframework.off.evaluator.server.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.spec.ECPoint;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** AC-10: only public EC P-256 and RSA >= 2048 keys; malformed or private JWKS refused whole. */
class JwksReaderTest {

  private static ECKey ec;
  private static RSAKey rsa;
  private static RSAKey shortRsa;
  private static ECKey p384;

  @BeforeAll
  static void keys() throws Exception {
    ec = new ECKeyGenerator(Curve.P_256).keyID("ec").generate();
    rsa = new RSAKeyGenerator(2048).keyID("rsa").generate();
    shortRsa = new RSAKeyGenerator(1024, true).keyID("short").generate();
    p384 = new ECKeyGenerator(Curve.P_384).keyID("p384").generate();
  }

  private static Optional<List<GatewayKey>> read(String json) {
    return JwksReader.read(json.getBytes(StandardCharsets.UTF_8));
  }

  private static String jwks(String... keys) {
    return "{\"keys\":[" + String.join(",", keys) + "]}";
  }

  private static String ecJson(String extra) {
    return "{\"kty\":\"EC\",\"crv\":\"P-256\",\"kid\":\"ec\",\"x\":\""
        + ec.getX()
        + "\",\"y\":\""
        + ec.getY()
        + "\""
        + extra
        + "}";
  }

  @Test
  void usesPublicP256AndRsaKeys() {
    Optional<List<GatewayKey>> keys =
        read(jwks(ec.toPublicJWK().toJSONString(), rsa.toPublicJWK().toJSONString()));
    assertThat(keys).isPresent();
    assertThat(keys.get())
        .extracting(GatewayKey::kid, GatewayKey::algorithm)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("ec", Algorithm.ES256),
            org.assertj.core.groups.Tuple.tuple("rsa", Algorithm.RS256));
    assertThat(read(jwks(ecJson(",\"use\":\"sig\",\"alg\":\"ES256\""))).orElseThrow()).hasSize(1);
    assertThat(read("{\"keys\":[]}").orElseThrow()).isEmpty();
  }

  @Test
  void refusesTheWholeJwksWhenMalformedOrPrivate() {
    for (String json :
        List.of(
            "",
            "not json",
            "[]",
            "{}",
            "{\"keys\":{}}",
            "{\"keys\":[1]}",
            "{\"keys\":[],\"keys\":[]}",
            jwks(ec.toPublicJWK().toJSONString(), ec.toJSONString()),
            jwks(rsa.toJSONString()),
            jwks("{\"kty\":\"oct\",\"kid\":\"s\",\"k\":\"AAAA\"}"),
            jwks(ecJson(",\"d\":\"AAAA\"")))) {
      assertThat(read(json)).as(json).isEmpty();
    }
  }

  @Test
  void skipsKeysItCannotUse() {
    String rsaPublic = rsa.toPublicJWK().toJSONString();
    BigInteger p =
        new BigInteger("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16);
    Base64.Encoder b64 = Base64.getUrlEncoder().withoutPadding();
    for (String key :
        List.of(
            "{\"kty\":\"EC\",\"crv\":\"P-256\",\"x\":\""
                + ec.getX()
                + "\",\"y\":\""
                + ec.getY()
                + "\"}",
            ecJson(",\"use\":\"enc\""),
            ecJson(",\"use\":7"),
            ecJson(",\"alg\":\"RS256\""),
            ecJson("").replace("\"kty\":\"EC\",", ""),
            ecJson("").replace("\"kid\":\"ec\"", "\"kid\":\"\""),
            ecJson("").replace("P-256", "P-384"),
            p384.toPublicJWK().toJSONString(),
            ecJson("").replace(ec.getY().toString(), ec.getX().toString()),
            ecJson("").replace(ec.getX().toString(), "AAAA"),
            ecJson("").replace(ec.getX().toString(), "!!"),
            "{\"kty\":\"EC\",\"crv\":\"P-256\",\"kid\":\"ec\",\"x\":\""
                + b64.encodeToString(fixed(p))
                + "\",\"y\":\""
                + ec.getY()
                + "\"}",
            shortRsa.toPublicJWK().toJSONString(),
            rsaPublic.replace("\"e\":\"AQAB\"", "\"e\":\"Ag\""),
            rsaPublic.replace("\"e\":\"AQAB\"", "\"e\":\"AQ\""),
            rsaPublic.replace("\"e\":\"AQAB\"", "\"e\":5"),
            "{\"kty\":\"OKP\",\"crv\":\"Ed25519\",\"kid\":\"o\",\"x\":\"AAAA\"}",
            "{\"kty\":5,\"kid\":\"n\"}")) {
      assertThat(read(jwks(key))).as(key).hasValueSatisfying(keys -> assertThat(keys).isEmpty());
    }
  }

  @Test
  void checksThatPointsAreOnTheCurve() throws Exception {
    BigInteger x = ec.toECPublicKey().getW().getAffineX();
    BigInteger y = ec.toECPublicKey().getW().getAffineY();
    assertThat(JwksReader.onCurve(new ECPoint(x, y))).isTrue();
    assertThat(JwksReader.onCurve(new ECPoint(x, y.add(BigInteger.ONE)))).isFalse();
    assertThat(JwksReader.onCurve(new ECPoint(x.negate(), y))).isFalse();
    assertThat(JwksReader.onCurve(new ECPoint(x, y.negate()))).isFalse();
  }

  private static byte[] fixed(BigInteger value) {
    byte[] raw = value.toByteArray();
    byte[] out = new byte[32];
    int copy = Math.min(raw.length, 32);
    System.arraycopy(raw, raw.length - copy, out, 32 - copy, copy);
    return out;
  }

  @Test
  void decodesOnlyStrictBase64Url() {
    assertThat(Base64Url.decode("AQAB")).hasValueSatisfying(b -> assertThat(b).hasSize(3));
    assertThat(Base64Url.decode("AQAB=")).isEmpty();
    assertThat(Base64Url.decode("A+/B")).isEmpty();
    assertThat(Base64Url.decode("A")).isEmpty();
    assertThat(Base64Url.decode("")).hasValueSatisfying(b -> assertThat(b).isEmpty());
  }
}
