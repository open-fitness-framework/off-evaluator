package org.openfitnessframework.off.evaluator.policy;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonNumber;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.CoverageKind;
import org.openfitnessframework.off.core.model.TrustPolicy;
import org.openfitnessframework.off.core.model.TrustedIssuer;
import org.openfitnessframework.off.core.model.TrustedKey;

/**
 * Compares two trust policies by meaning (PROJ-4, AC-21 to AC-26). Formatting, member order and
 * array order are no change; values omitted in favour of the specification's default are compared
 * as that default.
 */
public final class PolicyDiffer {

  /** Section 8.2: {@code allowedCoverage} defaults to {@code ["complete"]}. */
  static final JsonValue DEFAULT_COVERAGE =
      new JsonArray(List.of(new JsonString(CoverageKind.COMPLETE.specName())));

  /** Section 8.2: {@code evidenceAccess} defaults to {@code summary}. */
  static final JsonValue DEFAULT_EVIDENCE_ACCESS = new JsonString("summary");

  private PolicyDiffer() {}

  /**
   * Compares two policies given as bytes.
   *
   * @param oldBytes the old policy
   * @param newBytes the new policy, e.g. a candidate
   * @return the changes, or why a side cannot be compared
   */
  public static DiffResult diff(byte[] oldBytes, byte[] newBytes) {
    PolicyBytes.Reading oldReading = PolicyBytes.read(oldBytes);
    PolicyBytes.Reading newReading = PolicyBytes.read(newBytes);
    DiffResult problem = problem(DiffResult.Side.OLD, oldReading);
    if (problem == null) {
      problem = problem(DiffResult.Side.NEW, newReading);
    }
    if (problem != null) {
      return problem;
    }
    PolicyBytes.Valid o = (PolicyBytes.Valid) oldReading;
    PolicyBytes.Valid n = (PolicyBytes.Valid) newReading;
    return new DiffResult.Compared(compare(o.policy(), o.digest(), n.policy(), n.digest()));
  }

  private static @Nullable DiffResult problem(DiffResult.Side side, PolicyBytes.Reading reading) {
    return switch (reading) {
      case PolicyBytes.TooLarge t ->
          new DiffResult.TooLarge(side, t.size(), StoreInput.MAX_POLICY_BYTES);
      case PolicyBytes.Invalid i -> new DiffResult.InvalidPolicy(side, i.violations());
      case PolicyBytes.Valid v -> null;
    };
  }

  static PolicyDiff compare(
      TrustPolicy oldPolicy, String oldDigest, TrustPolicy newPolicy, String newDigest) {
    List<PolicyChange> changes = new ArrayList<>();
    setting(
        changes,
        "id",
        new JsonString(oldPolicy.id()),
        new JsonString(newPolicy.id()),
        null,
        v -> v);
    setting(
        changes,
        "version",
        new JsonString(oldPolicy.version()),
        new JsonString(newPolicy.version()),
        null,
        v -> v);
    issuers(changes, oldPolicy.trustedIssuers(), newPolicy.trustedIssuers());
    methods(changes, oldPolicy.allowedMethods(), newPolicy.allowedMethods());
    setting(
        changes,
        "maxAssessmentAgeSeconds",
        number(oldPolicy.maxAssessmentAgeSeconds()),
        number(newPolicy.maxAssessmentAgeSeconds()),
        null,
        v -> v);
    setting(
        changes,
        "allowedCoverage",
        coverage(oldPolicy.allowedCoverage()),
        coverage(newPolicy.allowedCoverage()),
        DEFAULT_COVERAGE,
        PolicyDiffer::elements);
    setting(
        changes,
        "evidenceAccess",
        oldPolicy.evidenceAccess() == null
            ? null
            : new JsonString(Objects.requireNonNull(oldPolicy.evidenceAccess()).specName()),
        newPolicy.evidenceAccess() == null
            ? null
            : new JsonString(Objects.requireNonNull(newPolicy.evidenceAccess()).specName()),
        DEFAULT_EVIDENCE_ACCESS,
        v -> v);
    return new PolicyDiff(oldPolicy.id(), newPolicy.id(), oldDigest, newDigest, changes);
  }

  /**
   * Compares one setting by its effective value: stated, else the default, else not set.
   *
   * @param meaning maps a value to what it means, e.g. an array to the set of its elements
   */
  static void setting(
      List<PolicyChange> changes,
      String location,
      @Nullable JsonValue oldStated,
      @Nullable JsonValue newStated,
      @Nullable JsonValue specificationDefault,
      Function<JsonValue, Object> meaning) {
    DiffValue oldValue = effective(oldStated, specificationDefault);
    DiffValue newValue = effective(newStated, specificationDefault);
    if (!Objects.equals(meaningOf(oldValue, meaning), meaningOf(newValue, meaning))) {
      changes.add(new PolicyChange(location, ChangeKind.CHANGED, oldValue, newValue));
    }
  }

  private static DiffValue effective(
      @Nullable JsonValue stated, @Nullable JsonValue specificationDefault) {
    if (stated != null) {
      return DiffValue.stated(stated);
    }
    return specificationDefault == null
        ? DiffValue.notSet()
        : DiffValue.specificationDefault(specificationDefault);
  }

  private static @Nullable Object meaningOf(DiffValue value, Function<JsonValue, Object> meaning) {
    JsonValue v = value.value();
    return v == null ? null : meaning.apply(v);
  }

  private static Object elements(JsonValue value) {
    return value instanceof JsonArray array ? new HashSet<>(array.elements()) : value;
  }

  private static @Nullable JsonValue number(@Nullable Long value) {
    return value == null ? null : new JsonNumber(Long.toString(value));
  }

  private static @Nullable JsonValue coverage(@Nullable List<CoverageKind> kinds) {
    return kinds == null
        ? null
        : new JsonArray(kinds.stream().map(k -> (JsonValue) new JsonString(k.specName())).toList());
  }

  private static void issuers(
      List<PolicyChange> changes, List<TrustedIssuer> oldIssuers, List<TrustedIssuer> newIssuers) {
    Map<String, TrustedIssuer> before = byKey(oldIssuers, TrustedIssuer::issuer);
    Map<String, TrustedIssuer> after = byKey(newIssuers, TrustedIssuer::issuer);
    for (TrustedIssuer issuer : before.values()) {
      if (!after.containsKey(issuer.issuer())) {
        changes.add(removed(issuerLocation(issuer.issuer()), issuer.toJson()));
      }
    }
    for (TrustedIssuer issuer : after.values()) {
      TrustedIssuer previous = before.get(issuer.issuer());
      String location = issuerLocation(issuer.issuer());
      if (previous == null) {
        changes.add(added(location, issuer.toJson()));
      } else {
        keys(changes, location, previous.keys(), issuer.keys());
        definitions(changes, location, previous.allowedDefinitions(), issuer.allowedDefinitions());
      }
    }
  }

  private static void keys(
      List<PolicyChange> changes,
      String issuerLocation,
      List<TrustedKey> oldKeys,
      List<TrustedKey> newKeys) {
    Map<String, TrustedKey> before = byKey(oldKeys, TrustedKey::id);
    Map<String, TrustedKey> after = byKey(newKeys, TrustedKey::id);
    for (TrustedKey key : before.values()) {
      if (!after.containsKey(key.id())) {
        changes.add(removed(issuerLocation + ".keys" + quoted(key.id()), key.toJson()));
      }
    }
    for (TrustedKey key : after.values()) {
      TrustedKey previous = before.get(key.id());
      String location = issuerLocation + ".keys" + quoted(key.id());
      if (previous == null) {
        changes.add(added(location, key.toJson()));
      } else if (!previous.equals(key)) {
        changes.add(
            new PolicyChange(
                location,
                ChangeKind.CHANGED,
                DiffValue.stated(previous.toJson()),
                DiffValue.stated(key.toJson())));
      }
    }
  }

  private static void definitions(
      List<PolicyChange> changes,
      String issuerLocation,
      List<ArtifactRef> oldRefs,
      List<ArtifactRef> newRefs) {
    Set<ArtifactRef> before = new LinkedHashSet<>(oldRefs);
    Set<ArtifactRef> after = new LinkedHashSet<>(newRefs);
    List<ArtifactRef> addedRefs = new ArrayList<>(after);
    addedRefs.removeAll(before);
    String prefix = issuerLocation + ".allowedDefinitions";
    for (ArtifactRef ref : before) {
      if (after.contains(ref)) {
        continue;
      }
      ArtifactRef replacement = takeSameId(addedRefs, ref.id());
      if (replacement == null) {
        changes.add(removed(prefix + quoted(ref.id()), ref.toJson()));
      } else {
        changes.add(
            new PolicyChange(
                prefix + quoted(ref.id()),
                ChangeKind.DIGEST_CHANGED,
                DiffValue.stated(ref.toJson()),
                DiffValue.stated(replacement.toJson())));
      }
    }
    for (ArtifactRef ref : addedRefs) {
      changes.add(added(prefix + quoted(ref.id()), ref.toJson()));
    }
  }

  private static @Nullable ArtifactRef takeSameId(List<ArtifactRef> refs, String id) {
    for (Iterator<ArtifactRef> it = refs.iterator(); it.hasNext(); ) {
      ArtifactRef ref = it.next();
      if (ref.id().equals(id)) {
        it.remove();
        return ref;
      }
    }
    return null;
  }

  private static void methods(
      List<PolicyChange> changes,
      @Nullable List<ArtifactRef> oldMethods,
      @Nullable List<ArtifactRef> newMethods) {
    if (oldMethods == null || newMethods == null) {
      // not set means no restriction (Section 5.3); adding or dropping the restriction is a change
      setting(
          changes,
          "allowedMethods",
          oldMethods == null ? null : refs(oldMethods),
          newMethods == null ? null : refs(newMethods),
          null,
          PolicyDiffer::elements);
      return;
    }
    Set<ArtifactRef> before = new LinkedHashSet<>(oldMethods);
    Set<ArtifactRef> after = new LinkedHashSet<>(newMethods);
    for (ArtifactRef ref : before) {
      if (!after.contains(ref)) {
        changes.add(removed("allowedMethods" + quoted(ref.id()), ref.toJson()));
      }
    }
    for (ArtifactRef ref : after) {
      if (!before.contains(ref)) {
        changes.add(added("allowedMethods" + quoted(ref.id()), ref.toJson()));
      }
    }
  }

  private static JsonValue refs(List<ArtifactRef> refs) {
    return new JsonArray(refs.stream().map(r -> (JsonValue) r.toJson()).toList());
  }

  private static <T> Map<String, T> byKey(List<T> values, Function<T, String> key) {
    Map<String, T> map = new LinkedHashMap<>();
    for (T value : values) {
      map.putIfAbsent(key.apply(value), value);
    }
    return map;
  }

  private static PolicyChange added(String location, JsonValue value) {
    return new PolicyChange(location, ChangeKind.ADDED, null, DiffValue.stated(value));
  }

  private static PolicyChange removed(String location, JsonValue value) {
    return new PolicyChange(location, ChangeKind.REMOVED, DiffValue.stated(value), null);
  }

  private static String issuerLocation(String issuer) {
    return "trustedIssuers" + quoted(issuer);
  }

  private static String quoted(String key) {
    return "[\"" + key.replace("\\", "\\\\").replace("\"", "\\\"") + "\"]";
  }
}
