package org.openfitnessframework.off.evaluator.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.groups.Tuple.tuple;
import static org.openfitnessframework.off.evaluator.policy.TestPolicies.ISSUER_A;
import static org.openfitnessframework.off.evaluator.policy.TestPolicies.ISSUER_B;
import static org.openfitnessframework.off.evaluator.policy.TestPolicies.POLICY;
import static org.openfitnessframework.off.evaluator.policy.TestPolicies.definition;
import static org.openfitnessframework.off.evaluator.policy.TestPolicies.example;
import static org.openfitnessframework.off.evaluator.policy.TestPolicies.issuer;
import static org.openfitnessframework.off.evaluator.policy.TestPolicies.key;
import static org.openfitnessframework.off.evaluator.policy.TestPolicies.policy;
import static org.openfitnessframework.off.evaluator.policy.TestPolicies.utf8;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonNumber;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;

class PolicyDifferTest {

  private static final String ISSUER_C = "https://c.example/issuer";
  private static final String D1 = "https://defs.example/d1";
  private static final String D2 = "https://defs.example/d2";
  private static final String D3 = "https://defs.example/d3";
  private static final String M1 = "https://methods.example/m1";
  private static final String M2 = "https://methods.example/m2";

  private static PolicyDiff compared(byte[] oldBytes, byte[] newBytes) {
    DiffResult result = PolicyDiffer.diff(oldBytes, newBytes);
    assertThat(result).isInstanceOf(DiffResult.Compared.class);
    return ((DiffResult.Compared) result).diff();
  }

  private static @Nullable JsonValue oldOf(PolicyChange change) {
    return Objects.requireNonNull(change.oldValue()).value();
  }

  private static @Nullable JsonValue newOf(PolicyChange change) {
    return Objects.requireNonNull(change.newValue()).value();
  }

  private static JsonValue json(String text) {
    return OffJson.parse(utf8(text)).value();
  }

  @Test
  void ac21ListsEveryChangeByMeaning() {
    String issuerAOld =
        issuer(
            ISSUER_A,
            List.of(key(ISSUER_A + "#k1"), key(ISSUER_A + "#k2"), key(ISSUER_A + "#k3")),
            List.of(definition(D1), definition(D2), definition(D3)));
    String rotatedK3 =
        "{\"id\":\""
            + ISSUER_A
            + "#k3\",\"algorithm\":\"ES256\",\"key\":"
            + TestPolicies.jwk("other key")
            + "}";
    String issuerANew =
        issuer(
            ISSUER_A,
            List.of(key(ISSUER_A + "#k1"), rotatedK3, key(ISSUER_A + "#k4")),
            List.of(definition(D1), definition(D2, "v2"), definition("https://defs.example/d4")));
    byte[] oldBytes =
        policy(
            POLICY,
            "1",
            List.of(issuerAOld, issuer(ISSUER_B)),
            ",\"allowedMethods\":[" + definition(M1) + "],\"maxAssessmentAgeSeconds\":60");
    byte[] newBytes =
        policy(
            POLICY,
            "2",
            List.of(issuerANew, issuer(ISSUER_C)),
            ",\"allowedMethods\":[" + definition(M2) + "],\"maxAssessmentAgeSeconds\":120");

    PolicyDiff diff = compared(oldBytes, newBytes);

    String a = "trustedIssuers[\"" + ISSUER_A + "\"]";
    assertThat(diff.changes())
        .extracting(PolicyChange::location, PolicyChange::kind)
        .containsExactly(
            tuple("version", ChangeKind.CHANGED),
            tuple("trustedIssuers[\"" + ISSUER_B + "\"]", ChangeKind.REMOVED),
            tuple(a + ".keys[\"" + ISSUER_A + "#k2\"]", ChangeKind.REMOVED),
            tuple(a + ".keys[\"" + ISSUER_A + "#k3\"]", ChangeKind.CHANGED),
            tuple(a + ".keys[\"" + ISSUER_A + "#k4\"]", ChangeKind.ADDED),
            tuple(a + ".allowedDefinitions[\"" + D2 + "\"]", ChangeKind.DIGEST_CHANGED),
            tuple(a + ".allowedDefinitions[\"" + D3 + "\"]", ChangeKind.REMOVED),
            tuple(a + ".allowedDefinitions[\"https://defs.example/d4\"]", ChangeKind.ADDED),
            tuple("trustedIssuers[\"" + ISSUER_C + "\"]", ChangeKind.ADDED),
            tuple("allowedMethods[\"" + M1 + "\"]", ChangeKind.REMOVED),
            tuple("allowedMethods[\"" + M2 + "\"]", ChangeKind.ADDED),
            tuple("maxAssessmentAgeSeconds", ChangeKind.CHANGED));
    assertThat(diff.changes().getFirst().oldValue())
        .isEqualTo(new DiffValue(new JsonString("1"), ValueSource.STATED));
    assertThat(diff.changes().getFirst().newValue())
        .isEqualTo(new DiffValue(new JsonString("2"), ValueSource.STATED));
    PolicyChange digestChanged = diff.changes().get(5);
    assertThat(oldOf(digestChanged)).isEqualTo(json(definition(D2)));
    assertThat(newOf(digestChanged)).isEqualTo(json(definition(D2, "v2")));
    PolicyChange keyChanged = diff.changes().get(3);
    assertThat(newOf(keyChanged)).isEqualTo(json(rotatedK3));
    assertThat(oldOf(diff.changes().getLast())).isEqualTo(new JsonNumber("60"));
    assertThat(newOf(diff.changes().getLast())).isEqualTo(new JsonNumber("120"));
    assertThat(diff.samePolicy()).isTrue();
    assertThat(diff.digestsEqual()).isFalse();
    assertThat(diff.noChangeInContent()).isFalse();
  }

  @Test
  void ac21SettingOrDroppingAllowedMethodsIsAChangeFromNotSet() {
    byte[] without = policy("1");
    byte[] with =
        policy(
            POLICY, "1", List.of(issuer(ISSUER_A)), ",\"allowedMethods\":[" + definition(M1) + "]");

    PolicyDiff added = compared(without, with);
    PolicyDiff dropped = compared(with, without);

    assertThat(added.changes())
        .containsExactly(
            new PolicyChange(
                "allowedMethods",
                ChangeKind.CHANGED,
                new DiffValue(null, ValueSource.NOT_SET),
                new DiffValue(new JsonArray(List.of(json(definition(M1)))), ValueSource.STATED)));
    assertThat(Objects.requireNonNull(dropped.changes().getFirst().newValue()).source())
        .isEqualTo(ValueSource.NOT_SET);
    PolicyDiff ageSet =
        compared(
            without,
            policy(POLICY, "1", List.of(issuer(ISSUER_A)), ",\"maxAssessmentAgeSeconds\":5"));
    assertThat(ageSet.changes())
        .extracting(PolicyChange::location, c -> Objects.requireNonNull(c.oldValue()).source())
        .containsExactly(tuple("maxAssessmentAgeSeconds", ValueSource.NOT_SET));
  }

  @Test
  void ac22FormattingAndOrderAreNoChangeInContent() {
    String k1 = key(ISSUER_A + "#k1");
    String k2 = key(ISSUER_A + "#k2");
    byte[] oldBytes =
        policy(
            POLICY,
            "1",
            List.of(
                issuer(ISSUER_A, List.of(k1, k2), List.of(definition(D1), definition(D2))),
                issuer(ISSUER_B)),
            ",\"allowedMethods\":[" + definition(M1) + "," + definition(M2) + "]");
    String reordered =
        "{\n  \"trustedIssuers\": ["
            + issuer(ISSUER_B)
            + ", "
            + issuer(ISSUER_A, List.of(k2, k1), List.of(definition(D2), definition(D1)))
            + "],\n  \"allowedMethods\": ["
            + definition(M2)
            + ","
            + definition(M1)
            + "],\n  \"version\": \"1\", \"id\": \""
            + POLICY
            + "\", \"type\": \"TrustPolicy\", \"specVersion\": \"0.3-draft\"\n}\n";

    PolicyDiff diff = compared(oldBytes, utf8(reordered));

    assertThat(diff.noChangeInContent()).isTrue();
    assertThat(diff.digestsEqual()).isFalse();
    PolicyDiff same = compared(example(), example());
    assertThat(same.noChangeInContent()).isTrue();
    assertThat(same.digestsEqual()).isTrue();
    byte[] compact = utf8(new String(example(), StandardCharsets.UTF_8).replaceAll("\\s+", ""));
    assertThat(compared(example(), compact).noChangeInContent()).isTrue();
  }

  @Test
  void ac23SpecificationDefaultsAreEffectiveValues() {
    byte[] omitted = policy("1");
    byte[] stated =
        policy(
            POLICY,
            "1",
            List.of(issuer(ISSUER_A)),
            ",\"allowedCoverage\":[\"complete\"],\"evidenceAccess\":\"summary\"");

    assertThat(compared(omitted, stated).noChangeInContent()).isTrue();
    assertThat(compared(stated, omitted).noChangeInContent()).isTrue();
  }

  @Test
  void ac23ValuesFromTheDefaultAreMarked() {
    // off-core 0.2.0 accepts only the default values, so the marking is shown on the comparison
    // of one setting directly, e.g. with a value an extension would allow
    JsonValue sampled =
        new JsonArray(List.of(new JsonString("complete"), new JsonString("sampled")));
    List<PolicyChange> changes = new ArrayList<>();

    PolicyDiffer.setting(
        changes, "allowedCoverage", null, sampled, PolicyDiffer.DEFAULT_COVERAGE, v -> v);
    PolicyDiffer.setting(
        changes,
        "evidenceAccess",
        new JsonString("summary"),
        null,
        PolicyDiffer.DEFAULT_EVIDENCE_ACCESS,
        v -> v);

    assertThat(changes)
        .containsExactly(
            new PolicyChange(
                "allowedCoverage",
                ChangeKind.CHANGED,
                new DiffValue(PolicyDiffer.DEFAULT_COVERAGE, ValueSource.SPECIFICATION_DEFAULT),
                new DiffValue(sampled, ValueSource.STATED)));
  }

  @Test
  void ac24DifferentPoliciesAreComparedAndMarked() {
    PolicyDiff diff = compared(policy("1"), policy(POLICY + "/other", "1"));

    assertThat(diff.samePolicy()).isFalse();
    assertThat(diff.oldPolicyId()).isEqualTo(POLICY);
    assertThat(diff.newPolicyId()).isEqualTo(POLICY + "/other");
    assertThat(diff.changes()).extracting(PolicyChange::location).containsExactly("id");
  }

  @Test
  void ac25InvalidOrTooLargeSidesGiveNoDiff() {
    byte[] tooLarge = new byte[StoreInput.MAX_POLICY_BYTES + 1];
    Arrays.fill(tooLarge, (byte) ' ');

    assertThat(PolicyDiffer.diff(policy("1"), utf8("{\"x\":1,\"x\":2}")))
        .isEqualTo(
            new DiffResult.InvalidPolicy(
                DiffResult.Side.NEW,
                List.of(
                    new PolicyViolation(
                        "/x", "DUPLICATE_MEMBER", new PolicyViolation.Position(7, 1, 8)))));
    assertThat(PolicyDiffer.diff(utf8("[]"), policy("1")))
        .isInstanceOf(DiffResult.InvalidPolicy.class)
        .extracting(r -> ((DiffResult.InvalidPolicy) r).side())
        .isEqualTo(DiffResult.Side.OLD);
    assertThat(PolicyDiffer.diff(policy("1"), tooLarge))
        .isEqualTo(new DiffResult.TooLarge(DiffResult.Side.NEW, tooLarge.length, 16_777_216));
    assertThat(PolicyDiffer.diff(tooLarge, utf8("{}")))
        .isEqualTo(new DiffResult.TooLarge(DiffResult.Side.OLD, tooLarge.length, 16_777_216));
  }

  @Test
  void ac26ADiffHoldsNoRetiredStateRecordsOrJudgements() {
    Set<String> components =
        Set.copyOf(
            Arrays.stream(PolicyDiff.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName)
                .toList());
    assertThat(components)
        .containsExactlyInAnyOrder(
            "oldPolicyId", "newPolicyId", "oldDigest", "newDigest", "changes");
    assertThat(Arrays.stream(ChangeKind.values()).map(Enum::name))
        .containsExactly("ADDED", "REMOVED", "CHANGED", "DIGEST_CHANGED");
  }

  @Test
  void valuesMustFitTheirKind() {
    DiffValue v = new DiffValue(new JsonString("x"), ValueSource.STATED);
    assertThatThrownBy(() -> new DiffValue(null, ValueSource.STATED))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new DiffValue(v.value(), ValueSource.NOT_SET))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new PolicyChange("x", ChangeKind.ADDED, v, v))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new PolicyChange("x", ChangeKind.REMOVED, v, v))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new PolicyChange("x", ChangeKind.CHANGED, null, v))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new PolicyChange("x", ChangeKind.CHANGED, v, null))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
