package org.openfitnessframework.off.evaluator.evaluate;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.TrustPolicy;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationRecord.PolicyState;
import org.openfitnessframework.off.evaluator.resolve.TrustPolicySource;

/**
 * Authorized trust policies given as files instead of the policy store (PROJ-9): the command line's
 * {@code --policy} files, or a conformance case's authorized policies. A policy is authorized by
 * its exact {@code id} and digest, whatever the organisation; {@link #byDigest} authorizes a pinned
 * policy whose digest is one of the files', whatever its pinned {@code id} (PROJ-14, AC-3). Their
 * bytes are the only source of a pinned trust policy. Immutable and thread-safe.
 */
public final class PolicyFiles implements PolicyAuthority, TrustPolicySource {

  /** Largest policy file: 16 MiB, as in the store. */
  public static final int MAX_POLICY_BYTES = 16 * 1024 * 1024;

  private final Set<ArtifactRef> authorized;
  private final Map<ArtifactRef, byte[]> bytes;
  private final boolean byDigest;

  /**
   * Creates the set.
   *
   * @param authorized the authorized policies
   * @param bytes the bytes of authorized policies that are at hand; a policy without bytes is
   *     authorized but cannot be resolved
   * @throws IllegalArgumentException if bytes are given for a policy that is not authorized
   */
  public PolicyFiles(Set<ArtifactRef> authorized, Map<ArtifactRef, byte[]> bytes) {
    this(authorized, bytes, false);
  }

  private PolicyFiles(
      Set<ArtifactRef> authorized, Map<ArtifactRef, byte[]> bytes, boolean byDigest) {
    this.byDigest = byDigest;
    this.authorized = Set.copyOf(new LinkedHashSet<>(authorized));
    if (!this.authorized.containsAll(bytes.keySet())) {
      throw new IllegalArgumentException("bytes for a policy that is not authorized");
    }
    this.bytes = Map.copyOf(new LinkedHashMap<>(bytes));
  }

  /**
   * Policy files that also authorize a pinned policy by its digest alone, whatever its pinned
   * {@code id} (PROJ-14, AC-3): for {@code ova evaluate --policy}. The files stay authorized under
   * their document {@code id}.
   *
   * @param files the policies by their document {@code id} and digest, with their bytes
   * @return the set
   */
  public static PolicyFiles byDigest(Map<ArtifactRef, byte[]> files) {
    return new PolicyFiles(files.keySet(), files, true);
  }

  /**
   * Checks bytes as a trust policy file: at most 16 MiB and accepted by off-core.
   *
   * @param bytes the file's bytes
   * @return the reference ({@code id} and SHA-256 of the bytes), or why it is not a policy
   */
  public static Checked check(byte[] bytes) {
    if (bytes.length > MAX_POLICY_BYTES) {
      return new Checked.TooLarge();
    }
    Validation<TrustPolicy> policy = TrustPolicy.read(bytes);
    if (!policy.isValid()) {
      return new Checked.Invalid(
          policy.violations().stream().map(v -> v.code().name()).distinct().sorted().toList());
    }
    return new Checked.Valid(new ArtifactRef(policy.value().id(), Digests.sha256(bytes)));
  }

  /** The outcome of {@link #check(byte[])}. */
  public sealed interface Checked {

    /**
     * A trust policy.
     *
     * @param ref its {@code id} and the SHA-256 of the bytes
     */
    record Valid(ArtifactRef ref) implements Checked {
      /** Checks that nothing is missing. */
      public Valid {
        Objects.requireNonNull(ref, "ref");
      }
    }

    /** Larger than 16 MiB; not read. */
    record TooLarge() implements Checked {}

    /**
     * Not accepted by off-core.
     *
     * @param codes off-core's violation codes, distinct and sorted
     */
    record Invalid(List<String> codes) implements Checked {
      /** Copies the codes. */
      public Invalid {
        codes = List.copyOf(codes);
      }
    }
  }

  @Override
  public Set<ArtifactRef> authorized(String organisation) {
    return authorized;
  }

  @Override
  public PolicyState state(String organisation, ArtifactRef ref) {
    return matching(ref) != null ? PolicyState.AUTHORIZED : PolicyState.NOT_IN_STORE;
  }

  @Override
  public Optional<byte[]> find(@Nullable String organisation, ArtifactRef ref) {
    ArtifactRef file = matching(ref);
    return file == null ? Optional.empty() : Optional.ofNullable(bytes.get(file));
  }

  /** The authorized reference a pinned one stands for, or {@code null}. */
  private @Nullable ArtifactRef matching(ArtifactRef ref) {
    if (authorized.contains(ref)) {
      return ref;
    }
    if (byDigest) {
      for (ArtifactRef file : authorized) {
        if (file.digest().equals(ref.digest())) {
          return file;
        }
      }
    }
    return null;
  }
}
