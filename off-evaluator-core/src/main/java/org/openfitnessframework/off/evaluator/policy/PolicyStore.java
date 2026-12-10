package org.openfitnessframework.off.evaluator.policy;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.evaluator.db.PolicyRepository;
import org.openfitnessframework.off.evaluator.observe.CoreMetrics;

/**
 * The trust policy store of all organisations (PROJ-4). Versions are write-once and identified by
 * organisation, policy {@code id} and the SHA-256 of their exact bytes; who acted and when is kept
 * in change records, never in a policy. Several instances can share one database: its unique
 * constraints and transactions hold the rules, not this object's memory.
 *
 * <p>Errors of the database surface as {@link StoreUnavailableException}; nothing is half-written.
 */
public final class PolicyStore {

  private final PolicyRepository repository;
  private final Clock clock;
  private final Supplier<UUID> uuids;

  /**
   * Creates the store.
   *
   * @param dataSource connections to the migrated {@code ova} database
   * @param clock the clock for the time of change records
   * @param uuids random UUIDs for pseudonyms
   */
  public PolicyStore(DataSource dataSource, Clock clock, Supplier<UUID> uuids) {
    this(dataSource, clock, uuids, CoreMetrics.NONE);
  }

  /**
   * Creates the store that reports the duration of every query (PROJ-13).
   *
   * @param dataSource connections to the {@code ova} database
   * @param clock the clock for the time of change records
   * @param uuids random UUIDs for pseudonyms
   * @param metrics receives the query durations
   */
  public PolicyStore(
      DataSource dataSource, Clock clock, Supplier<UUID> uuids, CoreMetrics metrics) {
    this.repository =
        new PolicyRepository(Objects.requireNonNull(dataSource, "dataSource"), metrics);
    this.clock = Objects.requireNonNull(clock, "clock");
    this.uuids = Objects.requireNonNull(uuids, "uuids");
  }

  /**
   * Adds bytes as a new version of the organisation (AC-1 to AC-9, AC-18).
   *
   * @param organisation the organisation
   * @param bytes the policy, stored exactly as given
   * @param kind published by an administrator or generated for open trust
   * @param sub who adds it
   * @return what happened; only {@link AddResult.Added} wrote anything
   */
  public AddResult add(String organisation, byte[] bytes, PolicyKind kind, String sub) {
    Objects.requireNonNull(bytes, "bytes");
    Objects.requireNonNull(kind, "kind");
    Optional<String> problem =
        StoreInput.organisationProblem(organisation).or(() -> StoreInput.subProblem(sub));
    if (problem.isPresent()) {
      return new AddResult.InvalidInput(problem.get());
    }
    return switch (PolicyBytes.read(bytes)) {
      case PolicyBytes.TooLarge t -> new AddResult.TooLarge(t.size(), StoreInput.MAX_POLICY_BYTES);
      case PolicyBytes.Invalid i -> new AddResult.InvalidPolicy(i.violations());
      case PolicyBytes.Valid v ->
          repository.insert(
              organisation,
              v.policy().id(),
              v.policy().version(),
              v.digest(),
              bytes,
              kind,
              sub,
              now());
    };
  }

  /**
   * Lists the organisation's policies, each with its versions in publication order (AC-12).
   *
   * @param organisation the organisation
   * @return the policies in the order of their first version; empty for an unknown organisation
   */
  public List<PolicyHistory> list(String organisation) {
    Map<String, List<PolicyVersion>> byPolicy = new LinkedHashMap<>();
    for (PolicyVersion version : repository.versions(organisation)) {
      byPolicy.computeIfAbsent(version.policyId(), id -> new ArrayList<>()).add(version);
    }
    return byPolicy.entrySet().stream()
        .map(e -> new PolicyHistory(e.getKey(), e.getValue()))
        .toList();
  }

  /**
   * Reads a version with its exact bytes, retired or not (AC-13, AC-16).
   *
   * @param organisation the organisation
   * @param ref the version
   * @return the version; empty if the organisation has no such version
   */
  public Optional<StoredPolicy> read(String organisation, VersionRef ref) {
    return repository.read(organisation, ref);
  }

  /**
   * Finds the newest version that is not retired, in publication order (AC-14).
   *
   * @param organisation the organisation
   * @param policyId the policy {@code id}
   * @return the version; empty if the policy is unknown or all its versions are retired
   */
  public Optional<PolicyVersion> newest(String organisation, String policyId) {
    return repository.newest(organisation, policyId);
  }

  /**
   * Returns the policies the organisation authorizes: every version that is not retired (AC-15).
   * Each call reads the database anew, so a retirement on any instance is seen by the next call.
   *
   * @param organisation the organisation
   * @return policy {@code id} and digest of each version; empty without versions
   */
  public Set<ArtifactRef> authorizedSet(String organisation) {
    Set<ArtifactRef> refs = new LinkedHashSet<>();
    for (Map.Entry<String, String> e : repository.authorized(organisation)) {
      refs.add(new ArtifactRef(e.getKey(), new Digest(Digest.SHA_256, e.getValue())));
    }
    return Set.copyOf(refs);
  }

  /**
   * Retires a version permanently, with its {@code retired} change record (AC-16 to AC-20).
   *
   * @param organisation the organisation
   * @param ref the version
   * @param sub who retires it
   * @return what happened; only {@link RetireResult.Retired} wrote anything
   */
  public RetireResult retire(String organisation, VersionRef ref, String sub) {
    Objects.requireNonNull(ref, "ref");
    Optional<String> problem = StoreInput.subProblem(sub);
    if (problem.isPresent()) {
      return new RetireResult.InvalidInput(problem.get());
    }
    return repository.retire(organisation, ref, sub, now());
  }

  /**
   * Compares two stored versions of the organisation (AC-21 to AC-26).
   *
   * @param organisation the organisation
   * @param oldRef the old version
   * @param newRef the new version
   * @return the changes, or which version the organisation does not have
   */
  public DiffResult diff(String organisation, VersionRef oldRef, VersionRef newRef) {
    Optional<StoredPolicy> oldPolicy = read(organisation, oldRef);
    if (oldPolicy.isEmpty()) {
      return new DiffResult.NotFound(DiffResult.Side.OLD);
    }
    Optional<StoredPolicy> newPolicy = read(organisation, newRef);
    if (newPolicy.isEmpty()) {
      return new DiffResult.NotFound(DiffResult.Side.NEW);
    }
    return PolicyDiffer.diff(oldPolicy.get().bytes(), newPolicy.get().bytes());
  }

  /**
   * Compares a stored version of the organisation with a candidate that is not stored.
   *
   * @param organisation the organisation
   * @param storedRef the stored version, the old side
   * @param candidate the candidate's bytes, the new side
   * @return the changes, the candidate's violations, or that the version is not found
   */
  public DiffResult diff(String organisation, VersionRef storedRef, byte[] candidate) {
    Objects.requireNonNull(candidate, "candidate");
    Optional<StoredPolicy> stored = read(organisation, storedRef);
    if (stored.isEmpty()) {
      return new DiffResult.NotFound(DiffResult.Side.OLD);
    }
    return PolicyDiffer.diff(stored.get().bytes(), candidate);
  }

  /**
   * Finds a version by digest alone; within an organisation the digest identifies one version,
   * because the policy {@code id} is part of the bytes (PROJ-5, AC-19).
   *
   * @param organisation the organisation
   * @param digest SHA-256 of the bytes, lower-case hex
   * @return the version, retired or not; empty if the organisation has no such version
   */
  public Optional<PolicyVersion> versionByDigest(String organisation, String digest) {
    return repository.versionByDigest(organisation, digest);
  }

  /**
   * Reads a version with its exact bytes by digest alone (PROJ-5, AC-20).
   *
   * @param organisation the organisation
   * @param digest SHA-256 of the bytes, lower-case hex
   * @return the version, retired or not; empty if the organisation has no such version
   */
  public Optional<StoredPolicy> readByDigest(String organisation, String digest) {
    return repository.readByDigest(organisation, digest);
  }

  /**
   * Lists one page of the organisation's policies: one entry per policy {@code id} in byte order,
   * with its newest version that is not retired and its number of versions (PROJ-5, AC-15).
   *
   * @param organisation the organisation
   * @param afterPolicyId the last policy {@code id} of the previous page, {@code null} for the
   *     first
   * @param limit most entries on the page, at least 1
   * @return the page; its key is the last policy {@code id} when more policies follow
   */
  public Page<PolicySummary, String> policies(
      String organisation, @Nullable String afterPolicyId, int limit) {
    requirePositive(limit);
    return repository.policies(organisation, afterPolicyId, limit);
  }

  /**
   * Lists one page of a policy's versions, newest first in publication order (PROJ-5, AC-16).
   *
   * @param organisation the organisation
   * @param policyId the policy {@code id}
   * @param version only this {@code version}, or {@code null} for all
   * @param beforePosition the key of the previous page, {@code null} for the first page
   * @param limit most versions on the page, at least 1
   * @return the page; its key continues the list when more versions follow
   */
  public Page<PolicyVersion, Long> versions(
      String organisation,
      String policyId,
      @Nullable String version,
      @Nullable Long beforePosition,
      int limit) {
    requirePositive(limit);
    return repository.versionsOf(organisation, policyId, version, beforePosition, limit);
  }

  /**
   * Retires a version named by digest alone, as {@link #retire(String, VersionRef, String)}.
   *
   * @param organisation the organisation
   * @param digest SHA-256 of the bytes, lower-case hex
   * @param sub who retires it
   * @return what happened; {@link RetireResult.NotFound} if the organisation has no such version
   */
  public RetireResult retireByDigest(String organisation, String digest, String sub) {
    Optional<String> problem = StoreInput.subProblem(sub);
    if (problem.isPresent()) {
      return new RetireResult.InvalidInput(problem.get());
    }
    Optional<PolicyVersion> version = versionByDigest(organisation, digest);
    if (version.isEmpty()) {
      return new RetireResult.NotFound();
    }
    return retire(organisation, VersionRef.byDigest(version.get().policyId(), digest), sub);
  }

  /**
   * Compares two stored versions named by digest alone (PROJ-5, AC-31).
   *
   * @param organisation the organisation
   * @param oldDigest digest of the old version
   * @param newDigest digest of the new version
   * @return the changes, or which version the organisation does not have
   */
  public DiffResult diffByDigest(String organisation, String oldDigest, String newDigest) {
    Optional<StoredPolicy> oldPolicy = readByDigest(organisation, oldDigest);
    if (oldPolicy.isEmpty()) {
      return new DiffResult.NotFound(DiffResult.Side.OLD);
    }
    Optional<StoredPolicy> newPolicy = readByDigest(organisation, newDigest);
    if (newPolicy.isEmpty()) {
      return new DiffResult.NotFound(DiffResult.Side.NEW);
    }
    return PolicyDiffer.diff(oldPolicy.get().bytes(), newPolicy.get().bytes());
  }

  /**
   * Compares a stored version named by digest alone with a candidate that is not stored (PROJ-5,
   * AC-32).
   *
   * @param organisation the organisation
   * @param storedDigest digest of the stored version, the old side
   * @param candidate the candidate's bytes, the new side
   * @return the changes, the candidate's violations, or that the version is not found
   */
  public DiffResult diffByDigest(String organisation, String storedDigest, byte[] candidate) {
    Objects.requireNonNull(candidate, "candidate");
    Optional<StoredPolicy> stored = readByDigest(organisation, storedDigest);
    if (stored.isEmpty()) {
      return new DiffResult.NotFound(DiffResult.Side.OLD);
    }
    return PolicyDiffer.diff(stored.get().bytes(), candidate);
  }

  private static void requirePositive(int limit) {
    if (limit < 1) {
      throw new IllegalArgumentException("limit must be at least 1");
    }
  }

  /**
   * Replaces a {@code sub} in every change record of every organisation by one new pseudonym {@code
   * erased:<uuid>} (AC-27 to AC-32). Changes no policy bytes, digest or retired state.
   *
   * @param sub the {@code sub}
   * @return the pseudonym and the counts; no pseudonym if no record carried the {@code sub}
   * @throws IllegalArgumentException if the {@code sub} breaks the store's rules
   */
  public Pseudonymisation pseudonymise(String sub) {
    Optional<String> problem = StoreInput.subProblem(sub);
    if (problem.isPresent()) {
      throw new IllegalArgumentException(problem.get());
    }
    return repository.pseudonymise(sub, StoreInput.ERASED_PREFIX + uuids.get());
  }

  /** The time of a change record; PostgreSQL keeps microseconds. */
  private Instant now() {
    return clock.instant().truncatedTo(ChronoUnit.MICROS);
  }
}
