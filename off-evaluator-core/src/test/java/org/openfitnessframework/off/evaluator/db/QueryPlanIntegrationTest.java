package org.openfitnessframework.off.evaluator.db;

import static org.assertj.core.api.Assertions.assertThat;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.statement.Query;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * PROJ-5 AC-39: with 100,000 versions of one organisation, every list page and every lookup by
 * digest uses an index and no sequential scan.
 */
class QueryPlanIntegrationTest {

  private static final String ORG = "org-a";
  private static final String X = "https://x.example/p";

  private static EmbeddedPostgres postgres;
  private static Jdbi jdbi;

  @BeforeAll
  static void fill() throws IOException {
    postgres = EmbeddedPostgres.start();
    new DatabaseMigrator()
        .migrate(
            new DatabaseSettings(
                postgres.getJdbcUrl("postgres", "postgres"), "postgres", "unused"));
    DataSource dataSource = postgres.getPostgresDatabase();
    jdbi = Jdbi.create(dataSource);
    jdbi.useHandle(h -> {
      // 100 policies with 1,000 versions each; every tenth version retired; another organisation
      h.execute(
          "INSERT INTO policy_version (organisation, policy_id, version, digest, content, size,"
              + " kind, retired)"
              + " SELECT CASE WHEN i <= 100000 THEN 'org-a' ELSE 'org-b' END,"
              + " 'https://x.example/p' || lpad((i % 100)::text, 3, '0'), i::text,"
              + " encode(sha256(i::text::bytea), 'hex'), '\\x7b7d'::bytea, 2, 'published',"
              + " i % 10 = 0"
              + " FROM generate_series(1, 110000) AS i");
      h.execute(
          "INSERT INTO policy_change (version_seq, action, sub, changed_at)"
              + " SELECT seq, 'published', 'alice', now() FROM policy_version");
      h.execute(
          "INSERT INTO policy_change (version_seq, action, sub, changed_at)"
              + " SELECT seq, 'retired', 'bob', now() FROM policy_version WHERE retired");
      h.execute("ANALYZE");
    });
    long versions =
        jdbi.withHandle(h ->
            h.createQuery("SELECT count(*) FROM policy_version WHERE organisation = 'org-a'")
                .mapTo(Long.class)
                .one());
    assertThat(versions).isEqualTo(100_000);
  }

  @AfterAll
  static void stop() throws IOException {
    postgres.close();
  }

  private static String plan(String sql, Map<String, Object> parameters) {
    return jdbi.withHandle((Handle h) -> {
      Query query = h.createQuery("EXPLAIN " + sql);
      parameters.forEach(query::bind);
      return String.join("\n", query.mapTo(String.class).list());
    });
  }

  private static void assertUsesIndexesOnly(String sql, Map<String, Object> parameters) {
    String plan = plan(sql, parameters);
    assertThat(plan).as(plan).doesNotContain("Seq Scan").containsPattern("Index (Only )?Scan");
  }

  @Test
  void lookupsByDigestUseAnIndex() {
    Map<String, Object> parameters =
        Map.of(
            "org",
            ORG,
            "digest",
            "0000000000000000000000000000000000000000000000000000000000000000");
    assertUsesIndexesOnly(PolicyRepository.VERSION_BY_DIGEST, parameters);
    assertUsesIndexesOnly(PolicyRepository.READ_BY_DIGEST, parameters);
  }

  @Test
  void pagesOfPoliciesUseIndexes() {
    assertUsesIndexesOnly(PolicyRepository.policiesSql(false), Map.of("org", ORG, "fetch", 101));
    assertUsesIndexesOnly(
        PolicyRepository.policiesSql(true), Map.of("org", ORG, "after", X + "050", "fetch", 101));
  }

  @Test
  void pagesOfVersionsUseIndexes() {
    for (boolean version : List.of(false, true)) {
      for (boolean before : List.of(false, true)) {
        assertUsesIndexesOnly(
            PolicyRepository.versionsSql(version, before),
            Map.of(
                "org",
                ORG,
                "policyId",
                X + "007",
                "version",
                "507",
                "before",
                50_000L,
                "fetch",
                101));
      }
    }
  }

  @Test
  void theListsReturnWhatTheyPromise() {
    PolicyRepository repository = new PolicyRepository(postgres.getPostgresDatabase());
    var policies = repository.policies(ORG, null, 1000);
    assertThat(policies.items()).hasSize(100);
    assertThat(policies.items().getFirst().policyId()).isEqualTo(X + "000");
    assertThat(policies.items().getFirst().versionCount()).isEqualTo(1000);
    var versions = repository.versionsOf(ORG, X + "007", null, null, 1000);
    assertThat(versions.items()).hasSize(1000);
    assertThat(versions.next()).isNull();
  }
}
