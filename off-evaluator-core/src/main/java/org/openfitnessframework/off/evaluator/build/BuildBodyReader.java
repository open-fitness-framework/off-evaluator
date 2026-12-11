package org.openfitnessframework.off.evaluator.build;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.Violation;
import org.openfitnessframework.off.core.json.JsonLimits;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssetBinding;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.core.value.Timestamps;
import org.openfitnessframework.off.core.value.Uris;

/**
 * Reads a build body (AC-3, AC-4, EC-3): strict JSON, a JSON object with only the allowed members,
 * each of the right form, every issue listed with its pointer and code; then fills in the defaults.
 * The command line reads its input file the same way, without {@code trustPolicy} (AC-27).
 * Stateless.
 */
public final class BuildBodyReader {

  /** Most characters of {@code subject.assetId}: the OFC's search limit (EC-3). */
  public static final int MAX_ASSET_ID_CHARACTERS = 2048;

  /** {@code subject.assetId} too long for the OFC's search (EC-3). */
  public static final String TOO_LONG = "TOO_LONG";

  /** Neither {@code profile} nor {@code purpose}, or a required member missing. */
  public static final String MISSING_MEMBER = "MISSING_MEMBER";

  /** Both {@code profile} and {@code purpose}. */
  public static final String CONFLICTING_MEMBER = "CONFLICTING_MEMBER";

  /** A member that a build body does not have. */
  public static final String UNKNOWN_MEMBER = "UNKNOWN_MEMBER";

  /** A member of the wrong JSON type. */
  public static final String WRONG_JSON_TYPE = "WRONG_JSON_TYPE";

  /** A string that is not an absolute URI. */
  public static final String INVALID_URI = "INVALID_URI";

  /** A string with a character the discovery line cannot carry (a control or line terminator). */
  public static final String INVALID_VALUE = "INVALID_VALUE";

  private static final Set<String> MEMBERS =
      Set.of("subject", "profile", "purpose", "trustPolicy", "trust", "scope", "evaluatedAt", "id");

  /** The one value of {@code trust} (PROJ-12, AC-1). */
  public static final String OPEN = "open";

  private BuildBodyReader() {}

  /** The end of reading. */
  public sealed interface Read {
    /** Not strict JSON, or not a JSON object ({@code 400 INVALID_BODY}). */
    record NotAnObject() implements Read {}

    /**
     * Every issue of the body ({@code 422 BUILD_INVALID}).
     *
     * @param violations the issues, in member order
     */
    record Invalid(List<BuildViolation> violations) implements Read {
      /** Copies the list. */
      public Invalid {
        violations = List.copyOf(violations);
      }
    }

    /**
     * A body to build from.
     *
     * @param body the body with its defaults
     */
    record Valid(BuildBody body) implements Read {}
  }

  /**
   * Parses bytes as one strict JSON object.
   *
   * @param bytes the body
   * @return the object; empty if the bytes are not strict JSON or not an object
   */
  public static Optional<JsonObject> object(byte[] bytes) {
    Validation<JsonValue> parsed = OffJson.parse(bytes, JsonLimits.DEFAULTS);
    if (!parsed.isValid() || !(parsed.value() instanceof JsonObject object)) {
      return Optional.empty();
    }
    return Optional.of(object);
  }

  /**
   * Reads a build body.
   *
   * @param bytes the body
   * @param withTrustPolicy whether exactly one of {@code trustPolicy} and {@code trust} is required
   *     (the API) or neither is a member at all (the command line)
   * @param clock for the default {@code evaluatedAt}
   * @param uuids for the default {@code id}
   * @return the body, its issues, or that it is not a JSON object
   */
  public static Read read(
      byte[] bytes, boolean withTrustPolicy, Clock clock, Supplier<UUID> uuids) {
    Optional<JsonObject> parsed = object(bytes);
    if (parsed.isEmpty()) {
      return new Read.NotAnObject();
    }
    JsonObject body = parsed.get();
    List<BuildViolation> violations = new ArrayList<>();
    for (String name : body.members().keySet()) {
      if (!MEMBERS.contains(name)
          || (!withTrustPolicy && (name.equals("trustPolicy") || name.equals("trust")))) {
        violations.add(new BuildViolation("/" + escape(name), UNKNOWN_MEMBER));
      }
    }

    JsonObject subject = null;
    String assetId = null;
    JsonValue subjectValue = body.get("subject").orElse(null);
    if (subjectValue == null) {
      violations.add(new BuildViolation("/subject", MISSING_MEMBER));
    } else if (subjectValue instanceof JsonObject s) {
      Validation<AssetBinding> binding = AssetBinding.read(s);
      add(violations, "/subject", binding.violations());
      if (s.get("assetId").orElse(null) instanceof JsonString id) {
        String value = id.value();
        if (value.codePointCount(0, value.length()) > MAX_ASSET_ID_CHARACTERS) {
          violations.add(new BuildViolation("/subject/assetId", TOO_LONG));
        } else if (!lineSafe(value)) {
          violations.add(new BuildViolation("/subject/assetId", INVALID_VALUE));
        }
      }
      if (binding.isValid()) {
        subject = s;
        assetId = binding.value().assetId();
      }
    } else {
      violations.add(new BuildViolation("/subject", WRONG_JSON_TYPE));
    }

    JsonValue profileValue = body.get("profile").orElse(null);
    JsonValue purposeValue = body.get("purpose").orElse(null);
    ArtifactRef profile = null;
    String purpose = null;
    if (profileValue == null && purposeValue == null) {
      violations.add(new BuildViolation("/profile", MISSING_MEMBER));
    } else if (profileValue != null && purposeValue != null) {
      violations.add(new BuildViolation("/purpose", CONFLICTING_MEMBER));
    }
    if (profileValue != null) {
      if (profileValue instanceof JsonObject) {
        Validation<ArtifactRef> ref = ArtifactRef.read(profileValue);
        add(violations, "/profile", ref.violations());
        profile = ref.isValid() ? ref.value() : null;
      } else {
        violations.add(new BuildViolation("/profile", WRONG_JSON_TYPE));
      }
    }
    if (purposeValue != null) {
      if (!(purposeValue instanceof JsonString p)) {
        violations.add(new BuildViolation("/purpose", WRONG_JSON_TYPE));
      } else if (!Uris.isAbsolute(p.value())) {
        violations.add(new BuildViolation("/purpose", INVALID_URI));
      } else {
        purpose = p.value();
      }
    }

    PolicyName policy = null;
    boolean openTrust = false;
    if (withTrustPolicy) {
      JsonValue trust = body.get("trust").orElse(null);
      JsonValue named = body.get("trustPolicy").orElse(null);
      if (trust != null && named != null) {
        // PROJ-12 AC-1: exactly one of them
        violations.add(new BuildViolation("/trust", CONFLICTING_MEMBER));
      } else if (trust != null) {
        if (!(trust instanceof JsonString value)) {
          violations.add(new BuildViolation("/trust", WRONG_JSON_TYPE));
        } else if (!value.value().equals(OPEN)) {
          violations.add(new BuildViolation("/trust", INVALID_VALUE));
        } else {
          openTrust = true;
        }
      } else {
        policy = policy(named, violations);
      }
    }

    JsonObject scope = scope(body.get("scope").orElse(null), violations);

    Instant evaluatedAt = clock.instant().truncatedTo(ChronoUnit.SECONDS);
    JsonValue time = body.get("evaluatedAt").orElse(null);
    if (time != null) {
      Validation<Instant> parsedTime = Timestamps.parse(time, "/evaluatedAt");
      add(violations, "", parsedTime.violations());
      if (parsedTime.isValid()) {
        evaluatedAt = parsedTime.value();
      }
    }

    String id = "urn:uuid:" + uuids.get().toString().toLowerCase(Locale.ROOT);
    JsonValue idValue = body.get("id").orElse(null);
    if (idValue != null) {
      Validation<String> checked = Uris.checkAbsolute(idValue, "/id");
      add(violations, "", checked.violations());
      if (checked.isValid()) {
        id = checked.value();
      }
    }

    if (!violations.isEmpty() || subject == null || assetId == null) {
      return new Read.Invalid(violations);
    }
    return new Read.Valid(
        new BuildBody(
            subject, assetId, profile, purpose, policy, openTrust, scope, evaluatedAt, id));
  }

  private static @Nullable PolicyName policy(
      @Nullable JsonValue value, List<BuildViolation> violations) {
    if (value == null) {
      violations.add(new BuildViolation("/trustPolicy", MISSING_MEMBER));
      return null;
    }
    if (!(value instanceof JsonObject object)) {
      violations.add(new BuildViolation("/trustPolicy", WRONG_JSON_TYPE));
      return null;
    }
    for (String name : object.members().keySet()) {
      if (!name.equals("id") && !name.equals("digest")) {
        violations.add(new BuildViolation("/trustPolicy/" + escape(name), UNKNOWN_MEMBER));
      }
    }
    String id = null;
    JsonValue idValue = object.get("id").orElse(null);
    if (idValue == null) {
      violations.add(new BuildViolation("/trustPolicy/id", MISSING_MEMBER));
    } else {
      Validation<String> checked = Uris.checkAbsolute(idValue, "/trustPolicy/id");
      add(violations, "", checked.violations());
      id = checked.isValid() ? checked.value() : null;
    }
    Digest digest = null;
    JsonValue digestValue = object.get("digest").orElse(null);
    boolean digestValid = true;
    if (digestValue != null) {
      Validation<Digest> read = Digest.read(digestValue);
      add(violations, "/trustPolicy/digest", read.violations());
      digestValid = read.isValid();
      digest = digestValid ? read.value() : null;
    }
    return id == null || !digestValid ? null : new PolicyName(id, digest);
  }

  /** EC-10: any scope that is an object with a string {@code kind} is passed on. */
  private static JsonObject scope(@Nullable JsonValue value, List<BuildViolation> violations) {
    Map<String, JsonValue> whole = new LinkedHashMap<>();
    whole.put("kind", new JsonString("whole"));
    JsonObject defaultScope = new JsonObject(whole);
    if (value == null) {
      return defaultScope;
    }
    if (!(value instanceof JsonObject object)) {
      violations.add(new BuildViolation("/scope", WRONG_JSON_TYPE));
      return defaultScope;
    }
    JsonValue kind = object.get("kind").orElse(null);
    if (kind == null) {
      violations.add(new BuildViolation("/scope/kind", MISSING_MEMBER));
    } else if (!(kind instanceof JsonString)) {
      violations.add(new BuildViolation("/scope/kind", WRONG_JSON_TYPE));
    }
    return object;
  }

  private static void add(List<BuildViolation> to, String prefix, List<Violation> violations) {
    for (Violation v : violations) {
      to.add(new BuildViolation(prefix + v.pointer(), v.code().name()));
    }
  }

  /**
   * Whether a value can stand in the discovery line: no control character, no line terminator and
   * no lone surrogate (off-core's rules for the evidence-set statement).
   */
  static boolean lineSafe(String value) {
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      if (Character.getType(c) == Character.CONTROL || c == '\u0085' || c == ' ' || c == ' ') {
        return false;
      }
      if (Character.isHighSurrogate(c)) {
        if (i + 1 < value.length() && Character.isLowSurrogate(value.charAt(i + 1))) {
          i++;
          continue;
        }
        return false;
      }
      if (Character.isLowSurrogate(c)) {
        return false;
      }
    }
    return true;
  }

  /** RFC 6901 escaping of one reference token. */
  static String escape(String name) {
    return name.replace("~", "~0").replace("/", "~1");
  }
}
