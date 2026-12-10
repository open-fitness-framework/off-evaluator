package org.openfitnessframework.off.evaluator.server.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.evaluator.db.DatabaseSettings;
import org.openfitnessframework.off.evaluator.policy.AddResult;
import org.openfitnessframework.off.evaluator.policy.PolicyKind;
import org.openfitnessframework.off.evaluator.policy.PolicyStore;
import org.openfitnessframework.off.evaluator.policy.VersionRef;
import org.openfitnessframework.off.evaluator.server.LogCapture;
import org.openfitnessframework.off.evaluator.server.TestDatabase;
import picocli.CommandLine;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** {@code ova pseudonymise} against embedded PostgreSQL migrated by {@code ova migrate}. */
class PseudonymiseCommandTest {

  private static final String SUB = "s-7c1e";
  private static final String POLICY = "https://org.example/policies/main";
  private static final UUID UUID_1 = UUID.fromString("5f0c1d7e-2a3b-4c5d-8e9f-0a1b2c3d4e5f");
  private static final AtomicInteger COUNTER = new AtomicInteger();

  private static EmbeddedPostgres postgres;

  @TempDir Path dir;

  private final StringWriter out = new StringWriter();
  private final StringWriter err = new StringWriter();
  private final LogCapture logs = new LogCapture();

  @org.junit.jupiter.api.AfterEach
  void stopCapturing() {
    logs.close();
  }

  private DataSource database;
  private Map<String, String> environment;

  @BeforeAll
  static void startPostgres() throws IOException {
    postgres = EmbeddedPostgres.start();
  }

  @AfterAll
  static void stopPostgres() throws IOException {
    postgres.close();
  }

  @BeforeEach
  void migratedDatabase() throws SQLException {
    String name = "pseudo_" + COUNTER.incrementAndGet();
    execute(postgres.getPostgresDatabase(), "CREATE DATABASE " + name);
    DatabaseSettings settings =
        new DatabaseSettings(postgres.getJdbcUrl("postgres", name), "postgres", "unused");
    environment = TestDatabase.environment(settings, dir);
    assertThat(Ova.commandLine(environment).execute("migrate")).isZero();
    database = postgres.getDatabase("postgres", name);
  }

  private int pseudonymise(Map<String, String> env, String... args) {
    CommandLine commandLine = new CommandLine(new PseudonymiseCommand(env, () -> UUID_1));
    commandLine.setOut(new PrintWriter(out, true));
    commandLine.setErr(new PrintWriter(err, true));
    return commandLine.execute(args);
  }

  /** Records of SUB: published and retired in org-a, generated in org-b; one of another sub. */
  private void recordsOfSub() {
    PolicyStore store = new PolicyStore(database, Clock.systemUTC(), UUID::randomUUID);
    assertThat(store.add("org-a", policy("1"), PolicyKind.PUBLISHED, SUB))
        .isInstanceOf(AddResult.Added.class);
    store.retire("org-a", VersionRef.byVersion(POLICY, "1"), SUB);
    assertThat(store.add("org-b", policy("1"), PolicyKind.GENERATED, SUB))
        .isInstanceOf(AddResult.Added.class);
    assertThat(store.add("org-b", policy("2"), PolicyKind.PUBLISHED, "other"))
        .isInstanceOf(AddResult.Added.class);
  }

  @Test
  void ac27ReplacesTheSubEverywhereByOnePseudonym() throws SQLException {
    recordsOfSub();
    String digests =
        query("SELECT string_agg(digest || retired, ',' ORDER BY seq) FROM policy_version");

    assertThat(pseudonymise(environment, "--sub", SUB)).isZero();

    assertThat(out.toString())
        .isEqualTo(
            "Pseudonym: erased:"
                + UUID_1
                + "\nChange records changed: 3\nOrganisations concerned: 2\n");
    assertThat(err.toString()).isEmpty();
    assertThat(LogCapture.fields(logs.single("pseudonymise.completed")))
        .containsEntry("recordsChanged", 3)
        .containsEntry("organisations", 2)
        .containsEntry("pseudonym", "erased:" + UUID_1);
    assertThat(out.toString() + logs.lines()).doesNotContain(SUB);
    assertThat(query("SELECT count(*) FROM policy_change WHERE sub = '" + SUB + "'"))
        .isEqualTo("0");
    assertThat(query("SELECT count(*) FROM policy_change WHERE sub = 'erased:" + UUID_1 + "'"))
        .isEqualTo("3");
    assertThat(query("SELECT count(*) FROM policy_change WHERE sub = 'other'")).isEqualTo("1");
    assertThat(query("SELECT string_agg(digest || retired, ',' ORDER BY seq) FROM policy_version"))
        .isEqualTo(digests);
  }

  @Test
  void ac28PrintsJsonWithStableMembers() {
    recordsOfSub();

    assertThat(pseudonymise(environment, "--sub", SUB, "--json")).isZero();

    JsonNode result = JsonMapper.builder().build().readTree(out.toString());
    assertThat(result.propertyNames())
        .containsExactly("pseudonym", "recordsChanged", "organisations");
    assertThat(result.get("pseudonym").asString()).isEqualTo("erased:" + UUID_1);
    assertThat(result.get("recordsChanged").asInt()).isEqualTo(3);
    assertThat(result.get("organisations").asInt()).isEqualTo(2);
    assertThat(out.toString() + err.toString() + logs.lines()).doesNotContain(SUB);
  }

  @Test
  void ac29AnUnknownSubChangesNothing() throws SQLException {
    recordsOfSub();

    assertThat(pseudonymise(environment, "--sub", "unknown")).isZero();
    assertThat(out.toString()).isEqualTo("No change record carries this sub; nothing changed.\n");
    assertThat(LogCapture.fields(logs.single("pseudonymise.completed")))
        .containsEntry("recordsChanged", 0)
        .containsEntry("pseudonym", null);
    assertThat(logs.lines()).doesNotContain("unknown");
    assertThat(pseudonymise(environment, "--sub", "unknown", "--json")).isZero();
    assertThat(out.toString())
        .endsWith("{\"pseudonym\":null,\"recordsChanged\":0,\"organisations\":0}\n");
    assertThat(query("SELECT count(*) FROM policy_change WHERE sub LIKE 'erased:%'"))
        .isEqualTo("0");
  }

  @Test
  void ec8ASecondRunFindsNothing() {
    recordsOfSub();
    assertThat(pseudonymise(environment, "--sub", SUB)).isZero();

    assertThat(pseudonymise(environment, "--sub", SUB)).isZero();
    assertThat(out.toString()).endsWith("No change record carries this sub; nothing changed.\n");
  }

  @Test
  void ac30InvalidInputExitsWith2BeforeConnecting() {
    // the database settings point to a closed port: exit 2, not 1, shows nothing was contacted
    Map<String, String> unreachable = TestDatabase.environment(TestDatabase.unreachable(), dir);

    assertThat(pseudonymise(unreachable)).isEqualTo(2);
    assertThat(err.toString()).contains("Missing required option: '--sub=SUB'");
    for (String sub : new String[] {"", "s".repeat(256), "erased:" + UUID_1}) {
      assertThat(pseudonymise(unreachable, "--sub", sub)).isEqualTo(2);
    }
    assertThat(logs.events("pseudonymise.refused"))
        .extracting(e -> LogCapture.fields(e).get("problem"))
        .contains("sub must have 1 to 255 characters", "sub must not start with erased:");
    assertThat(pseudonymise(Map.of(), "--sub", SUB)).isEqualTo(2);
    assertThat(LogCapture.fields(logs.single("config.invalid")))
        .containsEntry("command", "pseudonymise")
        .containsEntry("setting", "OVA_DATABASE_URL");
    assertThat(out.toString()).isEmpty();
  }

  @Test
  void ac31AnUnreachableDatabaseExitsWith1() {
    Map<String, String> unreachable = TestDatabase.environment(TestDatabase.unreachable(), dir);

    assertThat(pseudonymise(unreachable, "--sub", SUB)).isEqualTo(1);
    assertThat(logs.single("pseudonymise.failed").getLevel())
        .isEqualTo(ch.qos.logback.classic.Level.ERROR);
    assertThat(out.toString()).isEmpty();
  }

  @Test
  void ac31AStatementFailingPartWayChangesNoRecord() throws SQLException {
    recordsOfSub();
    // fail on the second record the statement updates
    execute(
        database,
        "CREATE FUNCTION fail_second() RETURNS trigger AS $$ BEGIN"
            + " IF OLD.seq = (SELECT max(seq) FROM policy_change WHERE sub = '"
            + SUB
            + "') THEN RAISE EXCEPTION 'test failure'; END IF; RETURN NEW; END $$ LANGUAGE plpgsql");
    execute(
        database,
        "CREATE TRIGGER fail_second BEFORE UPDATE ON policy_change"
            + " FOR EACH ROW EXECUTE FUNCTION fail_second()");

    assertThat(pseudonymise(environment, "--sub", SUB)).isEqualTo(1);

    assertThat(query("SELECT count(*) FROM policy_change WHERE sub = '" + SUB + "'"))
        .isEqualTo("3");
    assertThat(err.toString() + logs.lines()).doesNotContain(SUB);
    assertThat(LogCapture.fields(logs.single("pseudonymise.failed"))).containsKey("sqlState");
  }

  @Test
  void ac32ANewActionCarriesTheSubAgain() throws SQLException {
    recordsOfSub();
    assertThat(pseudonymise(environment, "--sub", SUB)).isZero();

    new PolicyStore(database, Clock.systemUTC(), UUID::randomUUID)
        .add("org-a", policy("2"), PolicyKind.PUBLISHED, SUB);

    assertThat(query("SELECT count(*) FROM policy_change WHERE sub = '" + SUB + "'"))
        .isEqualTo("1");
    assertThat(query("SELECT count(*) FROM policy_change WHERE sub = 'erased:" + UUID_1 + "'"))
        .isEqualTo("3");
  }

  @Test
  void ac33HelpListsTheSettingsExitCodesAndAnExample() {
    CommandLine commandLine = Ova.commandLine(Map.of());
    commandLine.setOut(new PrintWriter(out, true));
    commandLine.setErr(new PrintWriter(err, true));

    assertThat(commandLine.execute("pseudonymise", "--help")).isZero();
    assertThat(out.toString())
        .contains("Usage: ova pseudonymise")
        .contains("OVA_DATABASE_URL, OVA_DATABASE_USER and OVA_DATABASE_PASSWORD_FILE")
        .contains("pseudonym", "recordsChanged", "organisations")
        .contains("Example: ova pseudonymise --sub")
        .contains("Exit codes:")
        .contains("0   Done")
        .contains("1   The database")
        .contains("2   Invalid input");
    assertThat(commandLine.execute()).isZero();
    assertThat(err.toString()).contains("pseudonymise");
  }

  @Test
  void runsThroughTheOvaCommandLine() {
    CommandLine commandLine = Ova.commandLine(environment);
    commandLine.setOut(new PrintWriter(out, true));
    commandLine.setErr(new PrintWriter(err, true));

    assertThat(commandLine.execute("pseudonymise", "--sub", "nobody")).isZero();
    assertThat(out.toString()).contains("nothing changed");
  }

  private String query(String sql) throws SQLException {
    try (Connection c = database.getConnection();
        Statement s = c.createStatement();
        ResultSet rs = s.executeQuery(sql)) {
      rs.next();
      return rs.getString(1);
    }
  }

  private static void execute(DataSource dataSource, String sql) throws SQLException {
    try (Connection c = dataSource.getConnection();
        Statement s = c.createStatement()) {
      s.execute(sql);
    }
  }

  /** A valid policy with a public P-256 key generated at test time. */
  private static byte[] policy(String version) {
    String issuer = "https://a.example/issuer";
    String json =
        "{\"specVersion\":\"0.3-draft\",\"type\":\"TrustPolicy\",\"id\":\""
            + POLICY
            + "\",\"version\":\""
            + version
            + "\",\"trustedIssuers\":[{\"issuer\":\""
            + issuer
            + "\",\"keys\":[{\"id\":\""
            + issuer
            + "#k1\",\"algorithm\":\"ES256\",\"key\":"
            + jwk()
            + "}],\"allowedDefinitions\":[{\"id\":\"https://defs.example/d1\",\"digest\":"
            + "{\"algorithm\":\"sha-256\",\"value\":\""
            + "0".repeat(64)
            + "\"}}]}]}";
    return json.getBytes(StandardCharsets.UTF_8);
  }

  private static String jwk() {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
      generator.initialize(new ECGenParameterSpec("secp256r1"));
      ECPublicKey key = (ECPublicKey) generator.generateKeyPair().getPublic();
      return "{\"kty\":\"EC\",\"crv\":\"P-256\",\"x\":\""
          + coordinate(key.getW().getAffineX())
          + "\",\"y\":\""
          + coordinate(key.getW().getAffineY())
          + "\"}";
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String coordinate(BigInteger value) {
    byte[] raw = value.toByteArray();
    byte[] fixed = new byte[32];
    int copy = Math.min(raw.length, 32);
    System.arraycopy(raw, raw.length - copy, fixed, 32 - copy, copy);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(fixed);
  }
}
