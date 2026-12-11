package org.openfitnessframework.off.evaluator.server.cli;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationRecord.PolicyState;
import org.openfitnessframework.off.evaluator.evaluate.PolicyAuthority;
import org.openfitnessframework.off.evaluator.evaluate.PolicyFiles;
import org.openfitnessframework.off.evaluator.resolve.TrustPolicySource;

/**
 * The open-trust policy of {@code ova build-and-evaluate --open-trust} (PROJ-12, AC-20): nothing is
 * authorized until the build generates the policy and writes it to {@code --policy-out}; from then
 * on it is the only authorized policy and the only policy source. Thread-safe.
 */
final class GeneratedPolicyFile implements PolicyAuthority, TrustPolicySource {

  private volatile PolicyFiles files = new PolicyFiles(Set.of(), Map.of());

  /**
   * Makes the generated policy the only authorized one.
   *
   * @param ref its {@code id} and digest
   * @param bytes its exact bytes, as written to the file
   */
  void set(ArtifactRef ref, byte[] bytes) {
    files = new PolicyFiles(Set.of(ref), Map.of(ref, bytes.clone()));
  }

  @Override
  public Set<ArtifactRef> authorized(String organisation) {
    return files.authorized(organisation);
  }

  @Override
  public PolicyState state(String organisation, ArtifactRef ref) {
    return files.state(organisation, ref);
  }

  @Override
  public Optional<byte[]> find(@Nullable String organisation, ArtifactRef ref) {
    return files.find(organisation, ref);
  }
}
