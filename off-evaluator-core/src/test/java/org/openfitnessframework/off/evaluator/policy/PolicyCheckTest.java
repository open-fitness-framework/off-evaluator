package org.openfitnessframework.off.evaluator.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.openfitnessframework.off.evaluator.policy.TestPolicies.example;
import static org.openfitnessframework.off.evaluator.policy.TestPolicies.policy;
import static org.openfitnessframework.off.evaluator.policy.TestPolicies.sha256;
import static org.openfitnessframework.off.evaluator.policy.TestPolicies.utf8;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.evaluator.definition.SupportedSet;

class PolicyCheckTest {

  private static final String COMPLETENESS =
      "https://defs.example.org/off/attribute-completeness/1.0";
  private static final String CONFORMITY = "https://defs.example.org/off/schema-conformity/1.0";

  private static byte[] resource(String name) throws IOException {
    try (InputStream in =
        PolicyCheckTest.class.getResourceAsStream(
            "/spec-examples/appendix-a/definitions/" + name)) {
      return Objects.requireNonNull(in, name).readAllBytes();
    }
  }

  @Test
  void aValidPolicyHasItsIdVersionAndDigestAndNoNotesWithoutDefinitions() {
    byte[] bytes = policy("7");

    PolicyCheck.Result result = PolicyCheck.check(bytes, null);

    assertThat(result)
        .isEqualTo(new PolicyCheck.Valid(TestPolicies.POLICY, "7", sha256(bytes), List.of()));
  }

  @Test
  void notesEveryAllowedDefinitionTheSupportedSetDoesNotHold() throws IOException {
    byte[] completeness = resource("attribute-completeness-1.0.json");
    SupportedSet supported =
        SupportedSet.of(
                List.of(new ArtifactRef(COMPLETENESS, Digests.sha256(completeness))),
                List.of(completeness))
            .value();

    PolicyCheck.Valid valid = (PolicyCheck.Valid) PolicyCheck.check(example(), supported);

    assertThat(valid.version()).isEqualTo("3");
    assertThat(valid.notes()).hasSize(1);
    DraftNote note = valid.notes().get(0);
    assertThat(note.code()).isEqualTo(DraftNote.Code.DEFINITION_NOT_SUPPORTED);
    assertThat(note.issuer()).isEqualTo("https://validator.example/issuer");
    assertThat(Objects.requireNonNull(note.definition()).id()).isEqualTo(CONFORMITY);
  }

  @Test
  void anEmptySupportedSetNotesEveryDefinition() {
    PolicyCheck.Valid valid =
        (PolicyCheck.Valid) PolicyCheck.check(example(), SupportedSet.empty());

    assertThat(valid.notes())
        .extracting(n -> Objects.requireNonNull(n.definition()).id())
        .containsExactly(CONFORMITY, COMPLETENESS);
  }

  @Test
  void anInvalidPolicyListsItsViolationsWithThePositionOfASyntaxError() {
    PolicyCheck.Invalid invalid = (PolicyCheck.Invalid) PolicyCheck.check(utf8("{\"a\":"), null);

    assertThat(invalid.violations()).isNotEmpty();
    assertThat(invalid.violations().get(0).position()).isNotNull();
  }

  @Test
  void moreThan16MibIsTooLarge() {
    byte[] bytes = new byte[StoreInput.MAX_POLICY_BYTES + 1];

    assertThat(PolicyCheck.check(bytes, null))
        .isEqualTo(new PolicyCheck.TooLarge(bytes.length, StoreInput.MAX_POLICY_BYTES));
  }
}
