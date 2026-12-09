package org.openfitnessframework.off.evaluator.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.openfitnessframework.off.evaluator.policy.TestPolicies.POLICY;
import static org.openfitnessframework.off.evaluator.policy.TestPolicies.policy;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;
import org.openfitnessframework.off.evaluator.resolve.Outcome;
import org.openfitnessframework.off.evaluator.resolve.PinnedArtifacts;
import org.openfitnessframework.off.evaluator.resolve.ResolveResult;
import org.openfitnessframework.off.evaluator.resolve.Resolver;
import org.openfitnessframework.off.evaluator.resolve.ResolverSettings;
import org.openfitnessframework.off.evaluator.resolve.StoreTrustPolicies;

/** PROJ-6, AC-7: the trust policy from the organisation's versions that are not retired. */
class StoreTrustPoliciesIntegrationTest {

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
  void onlyTheOrganisationsVersionsThatAreNotRetiredResolve() {
    PolicyStore store =
        new PolicyStore(TestStore.freshDatabase(postgres), Clock.systemUTC(), UUID::randomUUID);
    byte[] current = policy(POLICY, "1");
    byte[] retired = policy(POLICY, "2");
    assertThat(store.add("org-a", current, PolicyKind.PUBLISHED, "alice"))
        .isInstanceOf(AddResult.Added.class);
    assertThat(store.add("org-a", retired, PolicyKind.PUBLISHED, "alice"))
        .isInstanceOf(AddResult.Added.class);
    store.retire("org-a", VersionRef.byVersion(POLICY, "2"), "alice");
    StoreTrustPolicies source = new StoreTrustPolicies(store);
    ArtifactRef currentRef = new ArtifactRef(POLICY, Digests.sha256(current));
    ArtifactRef retiredRef = new ArtifactRef(POLICY, Digests.sha256(retired));

    assertThat(source.find("org-a", currentRef))
        .hasValueSatisfying(b -> assertThat(b).isEqualTo(current));
    assertThat(source.find("org-a", retiredRef)).isEmpty();
    assertThat(source.find("org-b", currentRef)).isEmpty();
    assertThat(source.find(null, currentRef)).isEmpty();

    Resolver resolver =
        new Resolver(
            ResolverSettings.offline(),
            FetchRules.defaults(),
            host -> List.of(),
            source,
            Clock.systemUTC());
    ArtifactRef profile =
        new ArtifactRef("https://cat.test/profile", new Digest(Digest.SHA_256, "00".repeat(32)));
    ResolveResult.Completed result =
        (ResolveResult.Completed)
            resolver.resolve(
                "org-a", List.of(current), new PinnedArtifacts(profile, currentRef, List.of()));
    assertThat(result.record().entries().get(1).outcome())
        .isEqualTo(new Outcome.Resolved("policy-store", false));
    // the supplied copy of the policy is not used
    assertThat(result.record().unusedFiles()).hasSize(1);
  }
}
