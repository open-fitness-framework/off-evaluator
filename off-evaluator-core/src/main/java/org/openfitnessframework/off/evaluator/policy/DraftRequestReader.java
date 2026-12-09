package org.openfitnessframework.off.evaluator.policy;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.Violation;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonNull;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonPointer;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.TrustPolicy;
import org.openfitnessframework.off.core.value.Uris;
import org.openfitnessframework.off.evaluator.fetch.FetchLocation;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;

/**
 * Reads a draft request body (PROJ-8, AC-4 to AC-6): strict JSON, exactly the allowed members, and
 * every violation at once, each with its pointer. Policy-wide values are checked by off-core's own
 * {@code TrustPolicy} reader, so §8.2 has one source of truth.
 */
final class DraftRequestReader {

  /** Most entries of {@code trustedIssuers}. */
  static final int MAX_ISSUERS = 100;

  static final String INVALID_JSON = "INVALID_JSON";
  static final String WRONG_TYPE = "WRONG_TYPE";
  static final String MISSING_MEMBER = "MISSING_MEMBER";
  static final String UNKNOWN_MEMBER = "UNKNOWN_MEMBER";
  static final String INVALID_VALUE = "INVALID_VALUE";
  static final String INVALID_URI = "INVALID_URI";
  static final String URL_NOT_ALLOWED = "URL_NOT_ALLOWED";
  static final String DUPLICATE_ISSUER = "DUPLICATE_ISSUER";
  static final String DUPLICATE_KID = "DUPLICATE_KID";
  static final String BASE_REQUIRED = "BASE_REQUIRED";
  static final String URL_WITHOUT_JWKS = "URL_WITHOUT_JWKS";
  static final String KIDS_WITH_BASE = "KIDS_WITH_BASE";

  private static final Pattern HEX = Pattern.compile("[0-9a-f]{64}");
  private static final Set<String> TOP =
      Set.of(
          "version",
          "id",
          "base",
          "trustedIssuers",
          "allowedMethods",
          "maxAssessmentAgeSeconds",
          "allowedCoverage",
          "evidenceAccess");
  private static final Set<String> ISSUER = Set.of("issuer", "keys", "allowedDefinitions");
  private static final Set<String> KEYS = Set.of("from", "kids", "url");

  /** The outcome of reading. */
  sealed interface Reading {}

  /**
   * A valid request.
   *
   * @param request the request
   */
  record Valid(DraftRequest request) implements Reading {}

  /**
   * An invalid request.
   *
   * @param issuers entries of {@code trustedIssuers}, if it is an array
   * @param violations every violation, in document order
   */
  record Invalid(int issuers, List<DraftViolation> violations) implements Reading {}

  private final FetchRules rules;
  private final List<DraftViolation> violations = new ArrayList<>();

  private DraftRequestReader(FetchRules rules) {
    this.rules = rules;
  }

  /**
   * Reads a request body.
   *
   * @param body the body bytes
   * @param rules the fetch rules, for {@code url}
   * @return the request or every violation
   */
  static Reading read(byte[] body, FetchRules rules) {
    Validation<JsonValue> parsed = OffJson.parse(body);
    if (!parsed.isValid()) {
      List<DraftViolation> list = new ArrayList<>();
      for (Violation v : parsed.violations()) {
        list.add(new DraftViolation(v.pointer(), INVALID_JSON));
      }
      return new Invalid(0, list);
    }
    return new DraftRequestReader(rules).request(parsed.value());
  }

  private Reading request(JsonValue body) {
    if (!(body instanceof JsonObject object)) {
      violation("", WRONG_TYPE);
      return new Invalid(0, violations);
    }
    unknown(object, TOP, "");
    String version = null;
    Optional<JsonValue> v = object.get("version");
    if (v.isEmpty()) {
      violation("/version", MISSING_MEMBER);
    } else {
      version = nonEmptyString(v.get(), "/version");
    }
    String id = null;
    Optional<JsonValue> idValue = object.get("id");
    if (idValue.isPresent()) {
      id = string(idValue.get(), "/id");
      if (id != null) {
        offCore(Uris.checkAbsolute(id, "/id"));
      }
    }
    String base = null;
    Optional<JsonValue> baseValue = object.get("base");
    if (baseValue.isPresent()) {
      base = string(baseValue.get(), "/base");
      if (base != null && !HEX.matcher(base).matches()) {
        violation("/base", INVALID_VALUE);
      }
    }
    if (idValue.isEmpty() && baseValue.isEmpty()) {
      violation("/id", MISSING_MEMBER);
    }
    List<DraftRequest.Issuer> issuers = new ArrayList<>();
    int count = 0;
    Optional<JsonValue> issuersValue = object.get("trustedIssuers");
    if (issuersValue.isEmpty()) {
      violation("/trustedIssuers", MISSING_MEMBER);
    } else if (!(issuersValue.get() instanceof JsonArray array)) {
      violation("/trustedIssuers", WRONG_TYPE);
    } else {
      count = array.elements().size();
      if (count < 1 || count > MAX_ISSUERS) {
        violation("/trustedIssuers", INVALID_VALUE);
      }
      Set<String> seen = new HashSet<>();
      for (int i = 0; i < count; i++) {
        DraftRequest.Issuer issuer =
            issuer(
                array.elements().get(i),
                JsonPointer.append("/trustedIssuers", i),
                baseValue.isPresent(),
                seen);
        if (issuer != null) {
          issuers.add(issuer);
        }
      }
    }
    Map<String, Optional<JsonValue>> policyWide = new LinkedHashMap<>();
    for (String member : DraftRequest.POLICY_WIDE) {
      Optional<JsonValue> value = object.get(member);
      if (value.isEmpty()) {
        continue;
      }
      if (value.get() instanceof JsonNull) {
        policyWide.put(member, Optional.empty());
      } else {
        policyWideValue(member, value.get());
        policyWide.put(member, value);
      }
    }
    if (!violations.isEmpty() || version == null) {
      return new Invalid(count, violations);
    }
    return new Valid(new DraftRequest(version, id, base, issuers, policyWide));
  }

  private DraftRequest.@Nullable Issuer issuer(
      JsonValue value, String pointer, boolean hasBase, Set<String> seen) {
    int before = violations.size();
    if (!(value instanceof JsonObject object)) {
      violation(pointer, WRONG_TYPE);
      return null;
    }
    unknown(object, ISSUER, pointer);
    String issuer = null;
    String issuerPointer = pointer + "/issuer";
    Optional<JsonValue> issuerValue = object.get("issuer");
    if (issuerValue.isEmpty()) {
      violation(issuerPointer, MISSING_MEMBER);
    } else {
      issuer = string(issuerValue.get(), issuerPointer);
      if (issuer != null) {
        if (!offCore(Uris.checkHttps(issuer, issuerPointer))) {
          issuer = null;
        } else if (!seen.add(issuer)) {
          violation(issuerPointer, DUPLICATE_ISSUER);
        }
      }
    }
    DraftRequest.Source source = null;
    FetchLocation jwks = null;
    List<String> kids = null;
    String keysPointer = pointer + "/keys";
    Optional<JsonValue> keysValue = object.get("keys");
    if (keysValue.isEmpty()) {
      violation(keysPointer, MISSING_MEMBER);
    } else if (!(keysValue.get() instanceof JsonObject keys)) {
      violation(keysPointer, WRONG_TYPE);
    } else {
      unknown(keys, KEYS, keysPointer);
      source = source(keys, keysPointer, hasBase);
      kids = kids(keys, keysPointer, source);
      jwks = jwks(keys, keysPointer, source, issuer, issuerPointer);
    }
    List<ArtifactRef> definitions = definitions(object, pointer + "/allowedDefinitions");
    if (violations.size() > before || issuer == null || source == null) {
      return null;
    }
    return new DraftRequest.Issuer(issuer, source, jwks, kids, definitions);
  }

  private DraftRequest.@Nullable Source source(JsonObject keys, String pointer, boolean hasBase) {
    String fromPointer = pointer + "/from";
    Optional<JsonValue> from = keys.get("from");
    if (from.isEmpty()) {
      violation(fromPointer, MISSING_MEMBER);
      return null;
    }
    String text = string(from.get(), fromPointer);
    if (text == null) {
      return null;
    }
    DraftRequest.Source source =
        switch (text) {
          case "jwks" -> DraftRequest.Source.JWKS;
          case "ofc" -> DraftRequest.Source.OFC;
          case "base" -> DraftRequest.Source.BASE;
          default -> null;
        };
    if (source == null) {
      violation(fromPointer, INVALID_VALUE);
    } else if (source == DraftRequest.Source.BASE && !hasBase) {
      violation(fromPointer, BASE_REQUIRED);
    }
    return source;
  }

  private @Nullable List<String> kids(
      JsonObject keys, String pointer, DraftRequest.@Nullable Source source) {
    Optional<JsonValue> value = keys.get("kids");
    if (value.isEmpty()) {
      return null;
    }
    String kidsPointer = pointer + "/kids";
    if (source == DraftRequest.Source.BASE) {
      violation(kidsPointer, KIDS_WITH_BASE);
      return null;
    }
    if (!(value.get() instanceof JsonArray array)) {
      violation(kidsPointer, WRONG_TYPE);
      return null;
    }
    if (array.elements().isEmpty()) {
      violation(kidsPointer, INVALID_VALUE);
      return null;
    }
    List<String> kids = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    for (int i = 0; i < array.elements().size(); i++) {
      String kidPointer = JsonPointer.append(kidsPointer, i);
      String kid = string(array.elements().get(i), kidPointer);
      if (kid != null) {
        if (!seen.add(kid)) {
          violation(kidPointer, DUPLICATE_KID);
        }
        kids.add(kid);
      }
    }
    return kids;
  }

  private @Nullable FetchLocation jwks(
      JsonObject keys,
      String pointer,
      DraftRequest.@Nullable Source source,
      @Nullable String issuer,
      String issuerPointer) {
    Optional<JsonValue> url = keys.get("url");
    if (url.isPresent()) {
      String urlPointer = pointer + "/url";
      if (source != null && source != DraftRequest.Source.JWKS) {
        violation(urlPointer, URL_WITHOUT_JWKS);
        return null;
      }
      String text = string(url.get(), urlPointer);
      return text == null ? null : location(text, urlPointer);
    }
    if (source == DraftRequest.Source.BASE || source == null || issuer == null) {
      return null;
    }
    return location(issuer, issuerPointer);
  }

  private @Nullable FetchLocation location(String url, String pointer) {
    Optional<FetchLocation.NamedProblem> problem = FetchLocation.namedProblem(url, rules);
    if (problem.isPresent()) {
      violation(
          pointer,
          problem.get() == FetchLocation.NamedProblem.NOT_ABSOLUTE ? INVALID_URI : URL_NOT_ALLOWED);
      return null;
    }
    return FetchLocation.named(url, rules);
  }

  private List<ArtifactRef> definitions(JsonObject issuer, String pointer) {
    List<ArtifactRef> refs = new ArrayList<>();
    Optional<JsonValue> value = issuer.get("allowedDefinitions");
    if (value.isEmpty()) {
      violation(pointer, MISSING_MEMBER);
      return refs;
    }
    if (!(value.get() instanceof JsonArray array)) {
      violation(pointer, WRONG_TYPE);
      return refs;
    }
    if (array.elements().isEmpty()) {
      violation(pointer, INVALID_VALUE);
    }
    for (int i = 0; i < array.elements().size(); i++) {
      String refPointer = JsonPointer.append(pointer, i);
      Validation<ArtifactRef> ref = ArtifactRef.read(array.elements().get(i));
      if (ref.isValid()) {
        refs.add(ref.value());
      } else {
        for (Violation v : ref.violations()) {
          violation(refPointer + v.pointer(), v.code().name());
        }
      }
    }
    return refs;
  }

  /**
   * Checks a policy-wide value with off-core: a probe policy with only this member, keeping the
   * violations under the member.
   */
  private void policyWideValue(String member, JsonValue value) {
    Map<String, JsonValue> probe = new LinkedHashMap<>();
    probe.put("specVersion", new JsonString(PolicyDrafts.SPEC_VERSION));
    probe.put("type", new JsonString("TrustPolicy"));
    probe.put("id", new JsonString("https://probe.invalid/policy"));
    probe.put("version", new JsonString("probe"));
    probe.put("trustedIssuers", new JsonArray(List.of()));
    probe.put(member, value);
    Validation<TrustPolicy> read = TrustPolicy.read(new JsonObject(probe));
    String pointer = "/" + member;
    for (Violation v : read.violations()) {
      if (v.pointer().equals(pointer) || v.pointer().startsWith(pointer + "/")) {
        violation(v.pointer(), v.code().name());
      }
    }
  }

  // --- helpers ---------------------------------------------------------------------------------

  private void unknown(JsonObject object, Set<String> allowed, String pointer) {
    for (String name : object.members().keySet()) {
      if (!allowed.contains(name)) {
        violation(JsonPointer.append(pointer, name), UNKNOWN_MEMBER);
      }
    }
  }

  private @Nullable String string(JsonValue value, String pointer) {
    if (value instanceof JsonString s) {
      return s.value();
    }
    violation(pointer, WRONG_TYPE);
    return null;
  }

  private @Nullable String nonEmptyString(JsonValue value, String pointer) {
    String s = string(value, pointer);
    if (s != null && s.isEmpty()) {
      violation(pointer, INVALID_VALUE);
      return null;
    }
    return s;
  }

  private boolean offCore(Validation<?> validation) {
    for (Violation v : validation.violations()) {
      violation(v.pointer(), v.code().name());
    }
    return validation.isValid();
  }

  private void violation(String pointer, String code) {
    violations.add(new DraftViolation(pointer, code));
  }
}
