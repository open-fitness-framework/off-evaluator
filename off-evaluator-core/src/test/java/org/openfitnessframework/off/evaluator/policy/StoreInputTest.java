package org.openfitnessframework.off.evaluator.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class StoreInputTest {

  @Test
  void organisationsAndSubsHave1To255Characters() {
    assertThat(StoreInput.organisationProblem("o")).isEmpty();
    assertThat(StoreInput.organisationProblem("o".repeat(255))).isEmpty();
    assertThat(StoreInput.organisationProblem(""))
        .hasValue("organisation must have 1 to 255 characters");
    assertThat(StoreInput.organisationProblem("o".repeat(256))).isPresent();
    assertThat(StoreInput.organisationProblem("erased:x")).isEmpty();
    assertThat(StoreInput.subProblem("s".repeat(255))).isEmpty();
    assertThat(StoreInput.subProblem("")).hasValue("sub must have 1 to 255 characters");
    assertThat(StoreInput.subProblem("s".repeat(256))).isPresent();
  }

  @Test
  void subsMustNotLookLikeAPseudonym() {
    assertThat(StoreInput.subProblem("erased:1")).hasValue("sub must not start with erased:");
    assertThat(StoreInput.subProblem("Erased:1")).isEmpty();
    assertThat(StoreInput.subProblem("x\u0000")).hasValue("sub must not contain U+0000");
  }

  @Test
  void storeUnavailableKeepsOnlyTheSqlState() {
    StoreUnavailableException withoutState =
        new StoreUnavailableException(new IllegalStateException("bound value"));

    assertThat(withoutState).hasMessage("the policy store is unavailable").hasNoCause();
    assertThat(withoutState.sqlState()).isNull();
    assertThat(
            new StoreUnavailableException(
                    new RuntimeException(new java.sql.SQLException("bound value", "23505")))
                .getMessage())
        .isEqualTo("the policy store is unavailable (SQL state 23505)");
    assertThat(new StoreUnavailableException(new java.sql.SQLException("no state")).sqlState())
        .isNull();
  }

  @Test
  void kindsHaveTheirStoredNames() {
    assertThat(PolicyKind.fromCode("published")).isEqualTo(PolicyKind.PUBLISHED);
    assertThat(PolicyKind.fromCode("generated")).isEqualTo(PolicyKind.GENERATED);
    assertThatThrownBy(() -> PolicyKind.fromCode("retired"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void storedPolicyNeverShowsItsContentAndCopiesItsBytes() {
    PolicyVersion version =
        new PolicyVersion(
            "o", "https://p.example", "1", "ab", 3, PolicyKind.PUBLISHED, Instant.EPOCH, "s", null);
    byte[] bytes = {1, 2, 3};
    StoredPolicy stored = new StoredPolicy(version, bytes);
    bytes[0] = 9;

    assertThat(stored.bytes()).containsExactly(1, 2, 3);
    stored.bytes()[1] = 9;
    assertThat(stored.bytes()).containsExactly(1, 2, 3);
    assertThat(stored.toString()).endsWith("bytes=3 bytes]");
    assertThat(stored).isNotEqualTo(new StoredPolicy(version, new byte[] {1}));
    assertThat(stored).isNotEqualTo("other");
  }
}
