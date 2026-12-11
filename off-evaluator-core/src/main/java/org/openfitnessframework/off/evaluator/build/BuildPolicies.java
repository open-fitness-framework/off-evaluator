package org.openfitnessframework.off.evaluator.build;

import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.evaluator.policy.PolicyStore;
import org.openfitnessframework.off.evaluator.policy.PolicyVersion;
import org.openfitnessframework.off.evaluator.policy.StoredPolicy;

/**
 * The trust policy a build pins (AC-7, AC-8, AC-29): a version of the caller organisation's policy
 * in the store, or the one policy file of the command line.
 */
public interface BuildPolicies {

  /**
   * Finds the policy to pin.
   *
   * @param organisation the caller's organisation
   * @param name the named policy; {@code null} on the command line
   * @return the version with its bytes, or why there is none
   * @throws RuntimeException the policy store's failure ({@code StoreUnavailableException})
   */
  Lookup find(String organisation, @Nullable PolicyName name);

  /** The end of a lookup. */
  sealed interface Lookup {
    /**
     * The version to pin.
     *
     * @param ref its {@code id} and digest
     * @param bytes its exact bytes
     */
    // the bytes are only read
    @SuppressWarnings("ArrayRecordComponent")
    record Found(ArtifactRef ref, byte[] bytes) implements Lookup {
      /** Checks that nothing is missing. */
      public Found {
        Objects.requireNonNull(ref, "ref");
        Objects.requireNonNull(bytes, "bytes");
      }
    }

    /** The organisation holds no such version, or no version that is not retired. */
    record NotFound() implements Lookup {}

    /** The named version is retired. */
    record Retired() implements Lookup {}
  }

  /**
   * The policy store: by {@code id} alone the newest version that is not retired, by {@code id} and
   * digest that version of the organisation.
   *
   * @param store the store
   * @return the lookup
   */
  static BuildPolicies store(PolicyStore store) {
    Objects.requireNonNull(store, "store");
    return (organisation, name) -> {
      if (name == null) {
        return new Lookup.NotFound();
      }
      Digest digest = name.digest();
      Optional<StoredPolicy> stored;
      if (digest == null) {
        Optional<PolicyVersion> newest = store.newest(organisation, name.id());
        if (newest.isEmpty()) {
          return new Lookup.NotFound();
        }
        stored = store.readByDigest(organisation, newest.get().digest());
      } else {
        // off-core's Digest is always sha-256
        stored = store.readByDigest(organisation, digest.value());
      }
      if (stored.isEmpty() || !stored.get().version().policyId().equals(name.id())) {
        return new Lookup.NotFound();
      }
      if (stored.get().version().retired()) {
        return new Lookup.Retired();
      }
      return new Lookup.Found(
          new ArtifactRef(name.id(), new Digest(Digest.SHA_256, stored.get().version().digest())),
          stored.get().bytes());
    };
  }

  /**
   * One policy file, pinned whatever is named (the command line, AC-29).
   *
   * @param ref the file's policy {@code id} and SHA-256
   * @param bytes the file's bytes
   * @return the lookup
   */
  static BuildPolicies file(ArtifactRef ref, byte[] bytes) {
    Lookup found = new Lookup.Found(ref, bytes.clone());
    return (organisation, name) -> found;
  }
}
