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
import org.openfitnessframework.off.evaluator.evaluate.EvaluationRecord;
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
    // an id that is not the policy's document id (a digest nobody holds stays not in store)
    assertThat(
            authority.state(
                "org-a",
                new ArtifactRef("https://other.example/p", Digests.sha256(new byte[] {1}))))
        .isEqualTo(PolicyState.NOT_IN_STORE);
  }

  /** PROJ-14, AC-1, AC-2, AC-4, EC-5, EC-6: the pinned policy is matched by its digest. */
  @Test
  void pinnedPolicyIsMatchedByDigestWithinTheOrganisation() {
    PolicyStore store =
        new PolicyStore(TestStore.freshDatabase(postgres), Clock.systemUTC(), UUID::randomUUID);
    byte[] current = policy(POLICY, "1");
    byte[] retired = policy(POLICY, "2");
    byte[] onlyB = policy(POLICY, "3");
    store.add("org-a", current, PolicyKind.PUBLISHED, "alice");
    store.add("org-a", retired, PolicyKind.PUBLISHED, "alice");
    store.retire("org-a", VersionRef.byVersion(POLICY, "2"), "alice");
    store.add("org-b", current, PolicyKind.PUBLISHED, "bob");
    store.add("org-b", onlyB, PolicyKind.PUBLISHED, "bob");
    StorePolicyAuthority authority = new StorePolicyAuthority(store);
    ArtifactRef byLocation =
        new ArtifactRef("https://city.example/policies/off/1.json", Digests.sha256(current));

    // AC-1, AC-2: authorized whatever the pinned id; the record keeps the reference as pinned
    EvaluationRecord.PolicyEntry entry = authority.entry("org-a", byLocation);
    assertThat(entry.state()).isEqualTo(PolicyState.AUTHORIZED);
    assertThat(entry.ref()).isEqualTo(byLocation);
    assertThat(entry.kind()).isEqualTo(PolicyKind.PUBLISHED);
    // EC-6: the other organisation holding the same bytes authorizes its own
    assertThat(authority.state("org-b", byLocation)).isEqualTo(PolicyState.AUTHORIZED);
    // EC-5: only retired versions with that digest
    assertThat(
            authority.state(
                "org-a",
                new ArtifactRef(
                    "https://city.example/policies/off/2.json", Digests.sha256(retired))))
        .isEqualTo(PolicyState.RETIRED);
    // AC-4: a digest only another organisation holds is not in store, as an unknown one
    ArtifactRef otherOrganisation =
        new ArtifactRef("https://city.example/policies/off/3.json", Digests.sha256(onlyB));
    assertThat(authority.entry("org-a", otherOrganisation).state())
        .isEqualTo(PolicyState.NOT_IN_STORE);
    assertThat(authority.entry("org-a", otherOrganisation).kind()).isNull();
    assertThat(authority.state("org-c", byLocation)).isEqualTo(PolicyState.NOT_IN_STORE);
  }
}
