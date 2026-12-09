package org.openfitnessframework.off.evaluator.policy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.jose.P256PublicKey;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.KeyAlgorithm;
import org.openfitnessframework.off.core.model.PublicKeyJwk;
import org.openfitnessframework.off.core.model.TrustedKey;
import org.openfitnessframework.off.core.value.Uris;

/**
 * Reads an issuer's JWKS for a policy draft (PROJ-8, AC-11, AC-19): a JWKS with a private member is
 * refused as a whole; every other key is usable or left out for the first rule it breaks.
 */
final class DraftJwks {

  /** Members that only a private or symmetric key has. */
  static final Set<String> PRIVATE_MEMBERS = Set.of("d", "p", "q", "dp", "dq", "qi", "oth", "k");

  private DraftJwks() {}

  /** The outcome of reading a JWKS. */
  sealed interface Reading {}

  /** Not a JSON object with a {@code keys} array of objects. */
  record Invalid() implements Reading {}

  /** A key has a private member. */
  record PrivateKey() implements Reading {}

  /**
   * The keys, in JWKS order.
   *
   * @param keys every key, usable or left out
   */
  record Keys(List<Key> keys) implements Reading {
    Keys {
      keys = List.copyOf(keys);
    }
  }

  /**
   * One key of the JWKS.
   *
   * @param position its position in {@code keys}, from 0
   * @param kid its {@code kid}, if it is a string
   * @param leftOut the first rule it breaks; {@code null} if usable
   * @param policyKey the policy key ({@code id}, {@code algorithm}, {@code key} with {@code kty},
   *     {@code crv}, {@code x}, {@code y}); {@code null} if left out
   */
  record Key(
      int position,
      @Nullable String kid,
      DraftNote.@Nullable Code leftOut,
      @Nullable JsonObject policyKey) {}

  static Reading read(byte[] body) {
    Validation<JsonValue> parsed = OffJson.parse(body);
    if (!parsed.isValid()
        || !(parsed.value() instanceof JsonObject jwks)
        || !(jwks.get("keys").orElse(null) instanceof JsonArray array)) {
      return new Invalid();
    }
    for (JsonValue element : array.elements()) {
      if (!(element instanceof JsonObject key)) {
        return new Invalid();
      }
      for (String member : key.members().keySet()) {
        if (PRIVATE_MEMBERS.contains(member)) {
          return new PrivateKey();
        }
      }
    }
    List<Key> keys = new ArrayList<>();
    for (int i = 0; i < array.elements().size(); i++) {
      keys.add(key(i, (JsonObject) array.elements().get(i)));
    }
    return new Keys(keys);
  }

  private static Key key(int position, JsonObject key) {
    String kid = text(key, "kid");
    PublicKeyJwk jwk = p256(key);
    if (jwk == null) {
      return new Key(position, kid, DraftNote.Code.KEY_NOT_P256, null);
    }
    if (kid == null) {
      return new Key(position, null, DraftNote.Code.KEY_WITHOUT_KID, null);
    }
    Validation<TrustedKey> trusted = TrustedKey.of(kid, KeyAlgorithm.ES256, jwk);
    if (!Uris.checkHttps(kid, "").isValid() || !trusted.isValid()) {
      return new Key(position, kid, DraftNote.Code.KEY_KID_NOT_HTTPS, null);
    }
    Optional<JsonValue> alg = key.get("alg");
    if (alg.isPresent() && !new JsonString("ES256").equals(alg.get())) {
      return new Key(position, kid, DraftNote.Code.KEY_ALG_NOT_ES256, null);
    }
    Optional<JsonValue> use = key.get("use");
    if (use.isPresent() && !new JsonString("sig").equals(use.get())) {
      return new Key(position, kid, DraftNote.Code.KEY_USE_NOT_SIG, null);
    }
    Map<String, JsonValue> reduced = new LinkedHashMap<>();
    reduced.put("kty", new JsonString("EC"));
    reduced.put("crv", new JsonString("P-256"));
    reduced.put("x", new JsonString(jwk.x()));
    reduced.put("y", new JsonString(jwk.y()));
    Map<String, JsonValue> policyKey = new LinkedHashMap<>();
    policyKey.put("id", new JsonString(kid));
    policyKey.put("algorithm", new JsonString(KeyAlgorithm.ES256.specName()));
    policyKey.put("key", new JsonObject(reduced));
    return new Key(position, kid, null, new JsonObject(policyKey));
  }

  /** The key as a P-256 public key that off-core accepts; {@code null} otherwise. */
  private static @Nullable PublicKeyJwk p256(JsonObject key) {
    String x = text(key, "x");
    String y = text(key, "y");
    if (!"EC".equals(text(key, "kty"))
        || !"P-256".equals(text(key, "crv"))
        || x == null
        || y == null) {
      return null;
    }
    try {
      P256PublicKey point = P256PublicKey.fromCoordinates(x, y);
      Validation<PublicKeyJwk> jwk = PublicKeyJwk.of(point.x(), point.y());
      return jwk.isValid() && point.x().equals(x) && point.y().equals(y) ? jwk.value() : null;
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  private static @Nullable String text(JsonObject object, String member) {
    return object.get(member).orElse(null) instanceof JsonString s ? s.value() : null;
  }
}
