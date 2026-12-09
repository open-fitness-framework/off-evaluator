package org.openfitnessframework.off.evaluator.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.openfitnessframework.off.evaluator.policy.TestPolicies.POLICY;
import static org.openfitnessframework.off.evaluator.policy.TestPolicies.policy;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.time.Clock;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationRecord.PolicyState;
import org.openfitnessframework.off.evaluator.evaluate.StorePolicyAuthority;

/** PROJ-7, AC-18, AC-33: authorized policies and the pinned policy's state from the store. */
class StorePolicyAuthorityIntegrationTest {

  private static EmbeddedPostgres postgres;

  @BeforeAll
  static void startPostgres() throws IOException {
    postgres = EmbeddedPostgres.start();
  }

  @AfterAll
  static void stopPostgres() throws IOException {
    postgres.close();
  }

  @Test
  void authorizedRetiredAndNotInStore() {
    PolicyStore store =
        new PolicyStore(TestStore.freshDatabase(postgres), Clock.systemUTC(), UUID::randomUUID);
    byte[] current = policy(POLICY, "1");
    byte[] retired = policy(POLICY, "2");
    store.add("org-a", current, PolicyKind.PUBLISHED, "alice");
    store.add("org-a", retired, PolicyKind.PUBLISHED, "alice");
    store.retire("org-a", VersionRef.byVersion(POLICY, "2"), "alice");
    StorePolicyAuthority authority = new StorePolicyAuthority(store);
    ArtifactRef currentRef = new ArtifactRef(POLICY, Digests.sha256(current));
    ArtifactRef retiredRef = new ArtifactRef(POLICY, Digests.sha256(retired));

    assertThat(authority.authorized("org-a")).containsExactly(currentRef);
    assertThat(authority.authorized("org-b")).isEmpty();
    assertThat(authority.state("org-a", currentRef)).isEqualTo(PolicyState.AUTHORIZED);
    assertThat(authority.state("org-a", retiredRef)).isEqualTo(PolicyState.RETIRED);
    assertThat(authority.state("org-b", currentRef)).isEqualTo(PolicyState.NOT_IN_STORE);
    assertThat(
            authority.state(
                "org-a", new ArtifactRef("https://other.example/p", currentRef.digest())))
        .isEqualTo(PolicyState.NOT_IN_STORE);
  }
}
