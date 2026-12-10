package org.openfitnessframework.off.evaluator.db;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.JdbiException;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.evaluator.observe.CoreMetrics;
import org.openfitnessframework.off.evaluator.policy.AddResult;
import org.openfitnessframework.off.evaluator.policy.Page;
import org.openfitnessframework.off.evaluator.policy.PolicyKind;
import org.openfitnessframework.off.evaluator.policy.PolicySummary;
import org.openfitnessframework.off.evaluator.policy.PolicyVersion;
import org.openfitnessframework.off.evaluator.policy.Pseudonymisation;
import org.openfitnessframework.off.evaluator.policy.RetireResult;
import org.openfitnessframework.off.evaluator.policy.Retirement;
import org.openfitnessframework.off.evaluator.policy.StoreUnavailableException;
import org.openfitnessframework.off.evaluator.policy.StoredPolicy;
import org.openfitnessframework.off.evaluator.policy.VersionRef;

/**
 * The SQL of the trust policy store (migration {@code V1__policy_store.sql}). Every change is one
 * transaction; the unique constraints settle races between instances. Every query is limited to one
 * organisation, except pseudonymising.
 */
public final class PolicyRepository {

  private static final String SELECT_VERSION =
      "SELECT v.seq, v.organisation, v.policy_id, v.version, v.digest, v.size, v.kind,"
          + " a.sub AS added_by, a.changed_at AS added_at,"
          + " r.sub AS retired_by, r.changed_at AS retired_at"
          + " FROM policy_version v"
          + " JOIN policy_change a ON a.version_seq = v.seq AND a.action <> 'retired'"
          + " LEFT JOIN policy_change r ON r.version_seq = v.seq AND r.action = 'retired'";

  static final String VERSION_BY_DIGEST =
      SELECT_VERSION + " WHERE v.organisation = :org AND v.digest = :digest ORDER BY v.seq LIMIT 1";

  static final String READ_BY_DIGEST =
      "SELECT v.content, x.* FROM policy_version v JOIN ("
          + SELECT_VERSION
          + " WHERE v.organisation = :org AND v.digest = :digest"
          + ") x ON x.seq = v.seq ORDER BY v.seq LIMIT 1";

  /** The fixed names of the queries, the values of the label {@code query}. */
  public static final List<String> QUERIES =
      List.of(
          "insert",
          "versions",
          "read",
          "newest",
          "version_by_digest",
          "read_by_digest",
          "policies",
          "versions_of",
          "authorized",
          "retire",
          "pseudonymise");

  private final Jdbi jdbi;
  private final CoreMetrics metrics;

  /**
   * Creates the repository.
   *
   * @param dataSource connections to the {@code ova} database
   */
  public PolicyRepository(DataSource dataSource) {
    this(dataSource, CoreMetrics.NONE);
  }

  /**
   * Creates the repository that reports the duration of every query under its fixed name (PROJ-13):
   * {@link #QUERIES}.
   *
   * @param dataSource connections to the {@code ova} database
   * @param metrics receives the query durations
   */
  public PolicyRepository(DataSource dataSource, CoreMetrics metrics) {
    this.jdbi = Jdbi.create(dataSource);
    this.metrics = Objects.requireNonNull(metrics, "metrics");
  }

  /**
   * Stores a new version with its first change record, unless the organisation has the same bytes
   * or the same {@code version} under the policy {@code id} already.
   *
   * @param organisation the organisation
   * @param policyId the policy {@code id}
   * @param version the {@code version}
   * @param digest SHA-256 of the bytes
   * @param content the bytes
   * @param kind published or generated
   * @param sub who adds it
   * @param at when
   * @return {@code Added}, {@code AlreadyStored}, {@code RetiredVersion} or {@code VersionConflict}
   */
  public AddResult insert(
      String organisation,
      String policyId,
      String version,
      String digest,
      byte[] content,
      PolicyKind kind,
      String sub,
      Instant at) {
    return run(
        "insert",
        () ->
            jdbi.inTransaction(h -> {
              Optional<Long> seq =
                  h.createQuery(
                          "INSERT INTO policy_version"
                              + " (organisation, policy_id, version, digest, content, size,"
                              + " kind)"
                              + " VALUES (:org, :policyId, :version, :digest, :content, :size,"
                              + " :kind)"
                              + " ON CONFLICT DO NOTHING RETURNING seq")
                      .bind("org", organisation)
                      .bind("policyId", policyId)
                      .bind("version", version)
                      .bind("digest", digest)
                      .bind("content", content)
                      .bind("size", content.length)
                      .bind("kind", kind.code())
                      .mapTo(Long.class)
                      .findOne();
              if (seq.isPresent()) {
                record(h, seq.get(), kind.code(), sub, at);
                return new AddResult.Added(versionBySeq(h, seq.get()));
              }
              Optional<PolicyVersion> same =
                  find(h, organisation, VersionRef.byDigest(policyId, digest));
              if (same.isPresent()) {
                return same.get().retired()
                    ? new AddResult.RetiredVersion(same.get())
                    : new AddResult.AlreadyStored(same.get());
              }
              PolicyVersion conflict =
                  find(h, organisation, VersionRef.byVersion(policyId, version))
                      .orElseThrow(
                          () -> new IllegalStateException("insert refused without a conflict"));
              return new AddResult.VersionConflict(policyId, version, conflict.digest());
            }));
  }

  /**
   * Lists the versions of an organisation in publication order.
   *
   * @param organisation the organisation
   * @return the versions, retired ones included
   */
  public List<PolicyVersion> versions(String organisation) {
    return run(
        "versions",
        () ->
            jdbi.withHandle(h ->
                h.createQuery(SELECT_VERSION + " WHERE v.organisation = :org ORDER BY v.seq")
                    .bind("org", organisation)
                    .map((rs, ctx) -> version(rs))
                    .list()));
  }

  /**
   * Reads a version with its bytes.
   *
   * @param organisation the organisation
   * @param ref the version
   * @return the version, empty if the organisation has no such version
   */
  public Optional<StoredPolicy> read(String organisation, VersionRef ref) {
    return run(
        "read",
        () ->
            jdbi.withHandle(h ->
                h.createQuery(
                        "SELECT v.content, x.* FROM policy_version v JOIN ("
                            + SELECT_VERSION
                            + ") x ON x.seq = v.seq WHERE "
                            + condition("v", ref))
                    .bind("org", organisation)
                    .bind("policyId", ref.policyId())
                    .bind("key", key(ref))
                    .map((rs, ctx) -> new StoredPolicy(version(rs), rs.getBytes("content")))
                    .findOne()));
  }

  /**
   * Finds the newest version that is not retired, in publication order.
   *
   * @param organisation the organisation
   * @param policyId the policy {@code id}
   * @return the version, empty if there is none
   */
  public Optional<PolicyVersion> newest(String organisation, String policyId) {
    return run(
        "newest",
        () ->
            jdbi.withHandle(h ->
                h.createQuery(
                        SELECT_VERSION
                            + " WHERE v.organisation = :org AND v.policy_id = :policyId"
                            + " AND NOT v.retired ORDER BY v.seq DESC LIMIT 1")
                    .bind("org", organisation)
                    .bind("policyId", policyId)
                    .map((rs, ctx) -> version(rs))
                    .findOne()));
  }

  /**
   * Finds a version by digest alone; within an organisation the digest identifies one version,
   * because the policy {@code id} is part of the bytes.
   *
   * @param organisation the organisation
   * @param digest SHA-256 of the bytes, lower-case hex
   * @return the version, empty if the organisation has no such version
   */
  public Optional<PolicyVersion> versionByDigest(String organisation, String digest) {
    return run(
        "version_by_digest",
        () ->
            jdbi.withHandle(h ->
                h.createQuery(VERSION_BY_DIGEST)
                    .bind("org", organisation)
                    .bind("digest", digest)
                    .map((rs, ctx) -> version(rs))
                    .findOne()));
  }

  /**
   * Reads a version with its bytes by digest alone.
   *
   * @param organisation the organisation
   * @param digest SHA-256 of the bytes, lower-case hex
   * @return the version, empty if the organisation has no such version
   */
  public Optional<StoredPolicy> readByDigest(String organisation, String digest) {
    return run(
        "read_by_digest",
        () ->
            jdbi.withHandle(h ->
                h.createQuery(READ_BY_DIGEST)
                    .bind("org", organisation)
                    .bind("digest", digest)
                    .map((rs, ctx) -> new StoredPolicy(version(rs), rs.getBytes("content")))
                    .findOne()));
  }

  /**
   * Lists one page of the organisation's policies, one entry per policy {@code id} in byte order.
   * The ids are found by skipping from one id to the next in the index, so the cost depends on the
   * page size, not on the number of versions.
   *
   * @param organisation the organisation
   * @param afterPolicyId the last policy {@code id} of the previous page, {@code null} for the
   *     first
   * @param limit most entries on the page
   * @return the page; its key is the last policy {@code id} when more policies follow
   */
  public Page<PolicySummary, String> policies(
      String organisation, @Nullable String afterPolicyId, int limit) {
    String sql = policiesSql(afterPolicyId != null);
    List<PolicySummary> rows =
        run(
            "policies",
            () ->
                jdbi.withHandle(h -> {
                  var query = h.createQuery(sql).bind("org", organisation).bind("fetch", limit + 1);
                  if (afterPolicyId != null) {
                    query.bind("after", afterPolicyId);
                  }
                  return query.map((rs, ctx) -> summary(rs)).list();
                }));
    if (rows.size() <= limit) {
      return new Page<>(rows, null);
    }
    List<PolicySummary> page = rows.subList(0, limit);
    return new Page<>(page, page.get(limit - 1).policyId());
  }

  /**
   * Lists one page of a policy's versions, newest first in publication order.
   *
   * @param organisation the organisation
   * @param policyId the policy {@code id}
   * @param version only this {@code version}, or {@code null} for all
   * @param beforePosition the publication number of the last version of the previous page, {@code
   *     null} for the first page
   * @param limit most versions on the page
   * @return the page; its key is the publication number of the last version when more follow
   */
  public Page<PolicyVersion, Long> versionsOf(
      String organisation,
      String policyId,
      @Nullable String version,
      @Nullable Long beforePosition,
      int limit) {
    String sql = versionsSql(version != null, beforePosition != null);
    List<Map.Entry<Long, PolicyVersion>> rows =
        run(
            "versions_of",
            () ->
                jdbi.withHandle(h -> {
                  var query =
                      h.createQuery(sql)
                          .bind("org", organisation)
                          .bind("policyId", policyId)
                          .bind("fetch", limit + 1);
                  if (version != null) {
                    query.bind("version", version);
                  }
                  if (beforePosition != null) {
                    query.bind("before", beforePosition.longValue());
                  }
                  return query.map((rs, ctx) -> Map.entry(rs.getLong("seq"), version(rs))).list();
                }));
    List<PolicyVersion> versions = rows.stream().limit(limit).map(Map.Entry::getValue).toList();
    Long next = rows.size() > limit ? rows.get(limit - 1).getKey() : null;
    return new Page<>(versions, next);
  }

  /**
   * Returns policy {@code id} and digest of every version that is not retired.
   *
   * @param organisation the organisation
   * @return pairs of policy {@code id} and digest
   */
  public List<Map.Entry<String, String>> authorized(String organisation) {
    return run(
        "authorized",
        () ->
            jdbi.withHandle(h ->
                h.createQuery(
                        "SELECT policy_id, digest FROM policy_version"
                            + " WHERE organisation = :org AND NOT retired ORDER BY seq")
                    .bind("org", organisation)
                    .map((rs, ctx) -> Map.entry(rs.getString("policy_id"), rs.getString("digest")))
                    .list()));
  }

  /**
   * Retires a version with its change record, both or neither.
   *
   * @param organisation the organisation
   * @param ref the version
   * @param sub who retires it
   * @param at when
   * @return {@code Retired}, {@code AlreadyRetired} or {@code NotFound}
   */
  public RetireResult retire(String organisation, VersionRef ref, String sub, Instant at) {
    return run(
        "retire",
        () ->
            jdbi.inTransaction(h -> {
              Optional<Long> seq =
                  h.createQuery(
                          "UPDATE policy_version v SET retired = true WHERE "
                              + condition("v", ref)
                              + " AND NOT v.retired RETURNING v.seq")
                      .bind("org", organisation)
                      .bind("policyId", ref.policyId())
                      .bind("key", key(ref))
                      .mapTo(Long.class)
                      .findOne();
              if (seq.isPresent()) {
                record(h, seq.get(), "retired", sub, at);
                return new RetireResult.Retired(versionBySeq(h, seq.get()));
              }
              return find(h, organisation, ref)
                  .<RetireResult>map(RetireResult.AlreadyRetired::new)
                  .orElseGet(RetireResult.NotFound::new);
            }));
  }

  /**
   * Replaces a {@code sub} in every change record of every organisation, in one statement.
   *
   * @param sub the {@code sub}
   * @param pseudonym the pseudonym
   * @return the counts; the pseudonym only if a record changed
   */
  public Pseudonymisation pseudonymise(String sub, String pseudonym) {
    return run(
        "pseudonymise",
        () ->
            jdbi.inTransaction(h ->
                h.createQuery(
                        "WITH changed AS (UPDATE policy_change SET sub = :pseudonym"
                            + " WHERE sub = :sub RETURNING version_seq)"
                            + " SELECT count(*) AS records,"
                            + " count(DISTINCT v.organisation) AS organisations"
                            + " FROM changed c JOIN policy_version v ON v.seq = c.version_seq")
                    .bind("pseudonym", pseudonym)
                    .bind("sub", sub)
                    .map((rs, ctx) -> {
                      int records = rs.getInt("records");
                      return new Pseudonymisation(
                          records == 0 ? null : pseudonym, records, rs.getInt("organisations"));
                    })
                    .one()));
  }

  private static void record(Handle h, long versionSeq, String action, String sub, Instant at) {
    h.createUpdate(
            "INSERT INTO policy_change (version_seq, action, sub, changed_at)"
                + " VALUES (:seq, :action, :sub, :at)")
        .bind("seq", versionSeq)
        .bind("action", action)
        .bind("sub", sub)
        .bind("at", OffsetDateTime.ofInstant(at, ZoneOffset.UTC))
        .execute();
  }

  private static PolicyVersion versionBySeq(Handle h, long seq) {
    return h.createQuery(SELECT_VERSION + " WHERE v.seq = :seq")
        .bind("seq", seq)
        .map((rs, ctx) -> version(rs))
        .one();
  }

  private static Optional<PolicyVersion> find(Handle h, String organisation, VersionRef ref) {
    return h.createQuery(SELECT_VERSION + " WHERE " + condition("v", ref))
        .bind("org", organisation)
        .bind("policyId", ref.policyId())
        .bind("key", key(ref))
        .map((rs, ctx) -> version(rs))
        .findOne();
  }

  private static String condition(String alias, VersionRef ref) {
    String column =
        switch (ref) {
          case VersionRef.ByDigest d -> "digest";
          case VersionRef.ByVersion v -> "version";
        };
    return alias
        + ".organisation = :org AND "
        + alias
        + ".policy_id = :policyId AND "
        + alias
        + "."
        + column
        + " = :key";
  }

  private static String key(VersionRef ref) {
    return switch (ref) {
      case VersionRef.ByDigest d -> d.digest();
      case VersionRef.ByVersion v -> v.version();
    };
  }

  private static PolicyVersion version(ResultSet rs) throws SQLException {
    @Nullable String retiredBy = rs.getString("retired_by");
    Retirement retirement =
        retiredBy == null ? null : new Retirement(instant(rs, "retired_at"), retiredBy);
    return new PolicyVersion(
        rs.getString("organisation"),
        rs.getString("policy_id"),
        rs.getString("version"),
        rs.getString("digest"),
        rs.getLong("size"),
        PolicyKind.fromCode(rs.getString("kind")),
        instant(rs, "added_at"),
        rs.getString("added_by"),
        retirement);
  }

  /**
   * The SQL of a page of policies: a recursive "skip to the next id" scan over the byte-order
   * index, then the count and the newest version that is not retired per id.
   */
  static String policiesSql(boolean after) {
    String first =
        "SELECT policy_id FROM policy_version WHERE organisation = :org"
            + (after ? " AND policy_id COLLATE \"C\" > :after" : "")
            + " ORDER BY policy_id COLLATE \"C\" LIMIT 1";
    return "WITH RECURSIVE ids(policy_id) AS (("
        + first
        + ") UNION ALL SELECT (SELECT p.policy_id FROM policy_version p"
        + " WHERE p.organisation = :org AND p.policy_id COLLATE \"C\" > ids.policy_id"
        + " ORDER BY p.policy_id COLLATE \"C\" LIMIT 1)"
        + " FROM ids WHERE ids.policy_id IS NOT NULL)"
        + " SELECT i.policy_id,"
        + " (SELECT count(*) FROM policy_version c"
        + " WHERE c.organisation = :org AND c.policy_id = i.policy_id) AS version_count,"
        + " n.version AS newest_version, n.digest AS newest_digest"
        + " FROM (SELECT policy_id FROM ids WHERE policy_id IS NOT NULL LIMIT :fetch) i"
        + " LEFT JOIN LATERAL (SELECT l.version, l.digest FROM policy_version l"
        + " WHERE l.organisation = :org AND l.policy_id = i.policy_id AND NOT l.retired"
        + " ORDER BY l.seq DESC LIMIT 1) n ON true"
        + " ORDER BY i.policy_id COLLATE \"C\"";
  }

  /** The SQL of a page of a policy's versions, newest first. */
  static String versionsSql(boolean version, boolean before) {
    return SELECT_VERSION
        + " WHERE v.organisation = :org AND v.policy_id = :policyId"
        + (version ? " AND v.version = :version" : "")
        + (before ? " AND v.seq < :before" : "")
        + " ORDER BY v.seq DESC LIMIT :fetch";
  }

  private static PolicySummary summary(ResultSet rs) throws SQLException {
    @Nullable String newestVersion = rs.getString("newest_version");
    @Nullable String newestDigest = rs.getString("newest_digest");
    PolicySummary.Newest newest =
        newestVersion == null || newestDigest == null
            ? null
            : new PolicySummary.Newest(newestVersion, newestDigest);
    return new PolicySummary(rs.getString("policy_id"), newest, rs.getLong("version_count"));
  }

  private static Instant instant(ResultSet rs, String column) throws SQLException {
    return Objects.requireNonNull(rs.getObject(column, OffsetDateTime.class)).toInstant();
  }

  /** Runs one query under its fixed name and reports its duration (PROJ-13, AC-18). */
  private <T> T run(String query, Supplier<T> work) {
    long start = System.nanoTime();
    try {
      return work.get();
    } catch (JdbiException e) {
      throw new StoreUnavailableException(e);
    } finally {
      metrics.query(query, System.nanoTime() - start);
    }
  }
}
