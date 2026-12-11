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
import org.openfitnessframework.off.evaluator.build.BuildPolicies;
import org.openfitnessframework.off.evaluator.build.PolicyName;

/** PROJ-11, AC-7, AC-8: the trust policy a build pins from the store. */
class BuildPoliciesIntegrationTest {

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
  void newestNotRetiredByIdAndExactVersionsByDigest() {
    PolicyStore store =
        new PolicyStore(TestStore.freshDatabase(postgres), Clock.systemUTC(), UUID::randomUUID);
    byte[] one = policy(POLICY, "1");
    byte[] two = policy(POLICY, "2");
    byte[] three = policy(POLICY, "3");
    byte[] other = policy("https://org.example/policies/other", "1");
    store.add("org-a", one, PolicyKind.PUBLISHED, "alice");
    store.add("org-a", two, PolicyKind.PUBLISHED, "alice");
    store.add("org-a", three, PolicyKind.PUBLISHED, "alice");
    store.add("org-a", other, PolicyKind.PUBLISHED, "alice");
    store.add("org-b", policy(POLICY, "9"), PolicyKind.PUBLISHED, "bob");
    store.retire("org-a", VersionRef.byVersion(POLICY, "3"), "alice");
    BuildPolicies policies = BuildPolicies.store(store);

    // AC-7: the newest that is not retired
    assertFound(policies.find("org-a", new PolicyName(POLICY, null)), two);
    assertThat(policies.find("org-c", new PolicyName(POLICY, null)))
        .isInstanceOf(BuildPolicies.Lookup.NotFound.class);
    // AC-8: an exact version, a retired one, one of another organisation or policy id
    assertFound(policies.find("org-a", new PolicyName(POLICY, Digests.sha256(one))), one);
    assertThat(policies.find("org-a", new PolicyName(POLICY, Digests.sha256(three))))
        .isInstanceOf(BuildPolicies.Lookup.Retired.class);
    assertThat(policies.find("org-b", new PolicyName(POLICY, Digests.sha256(one))))
        .isInstanceOf(BuildPolicies.Lookup.NotFound.class);
    assertThat(policies.find("org-a", new PolicyName(POLICY, Digests.sha256(other))))
        .isInstanceOf(BuildPolicies.Lookup.NotFound.class);
    assertThat(policies.find("org-a", null)).isInstanceOf(BuildPolicies.Lookup.NotFound.class);
    // all versions retired
    store.retire("org-a", VersionRef.byVersion(POLICY, "1"), "alice");
    store.retire("org-a", VersionRef.byVersion(POLICY, "2"), "alice");
    assertThat(policies.find("org-a", new PolicyName(POLICY, null)))
        .isInstanceOf(BuildPolicies.Lookup.NotFound.class);
  }

  private static void assertFound(BuildPolicies.Lookup lookup, byte[] bytes) {
    assertThat(lookup).isInstanceOf(BuildPolicies.Lookup.Found.class);
    BuildPolicies.Lookup.Found found = (BuildPolicies.Lookup.Found) lookup;
    assertThat(found.ref()).isEqualTo(new ArtifactRef(POLICY, Digests.sha256(bytes)));
    assertThat(found.bytes()).isEqualTo(bytes);
  }
}
