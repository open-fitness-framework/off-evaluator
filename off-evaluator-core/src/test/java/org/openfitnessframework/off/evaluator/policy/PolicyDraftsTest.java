package org.openfitnessframework.off.evaluator.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.openfitnessframework.off.evaluator.policy.DraftStubs.ec;
import static org.openfitnessframework.off.evaluator.policy.DraftStubs.jwks;
import static org.openfitnessframework.off.evaluator.policy.DraftStubs.rsa;

import java.net.InetAddress;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.TrustPolicy;
import org.openfitnessframework.off.evaluator.definition.DefinitionFolder;
import org.openfitnessframework.off.evaluator.definition.SupportedSet;
import org.openfitnessframework.off.evaluator.fetch.FetchLocation;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;
import org.openfitnessframework.off.evaluator.fetch.Fetcher;

/** Policy drafts in the core (PROJ-8): keys, notes, issues, base, fetching and limits. */
class PolicyDraftsTest {

  private static final String ORG = "org-a";
  private static final String KEYS = "keys.test";
  private static final String OFC_HOST = "ofc.test";
  private static final String ISSUER_HOST = "issuer.test";
  private static final String P = "https://org.example/policies/main";
  private static final String SUPPORTED_ID =
      "https://defs.example.org/off/attribute-completeness/1.0";

  @TempDir static Path dir;

  private static DraftStubs.Stub keys;
  private static DraftStubs.Stub ofc;
  private static DraftStubs.TlsStub issuerHost;
  private static FetchRules rules;
  private static SupportedSet supported;
  private static String supportedDefinition;

  private final MemoryStore store = new MemoryStore();

  @BeforeAll
  static void start() throws Exception {
    keys = new DraftStubs.Stub();
    ofc = new DraftStubs.Stub();
    issuerHost = DraftStubs.TlsStub.start(dir, ISSUER_HOST);
    rules =
        FetchRules.of(
            List.of(KEYS, OFC_HOST, ISSUER_HOST), FetchRules.readCertificates(issuerHost.caFile));
    supported = DefinitionFolder.read(definitions());
    var listed = supported.listed().stream().filter(l -> l.ref().id().equals(SUPPORTED_ID));
    var ref = listed.findFirst().orElseThrow().ref();
    supportedDefinition =
        "{\"id\":\""
            + ref.id()
            + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
            + ref.digest().value()
            + "\"}}";
  }

  @AfterAll
  static void stop() {
    keys.close();
    ofc.close();
    issuerHost.close();
  }

  private static Path definitions() throws URISyntaxException {
    return Path.of(
        Objects.requireNonNull(
                PolicyDraftsTest.class.getResource("/spec-examples/appendix-a/definitions"))
            .toURI());
  }

  // --- helpers ---------------------------------------------------------------------------------

  /** A policy store in memory. */
  static final class MemoryStore implements PolicyDrafts.Store {
    final Map<String, byte[]> versions = new HashMap<>();
    final Set<String> stored = new HashSet<>();
    boolean down;

    String add(byte[] bytes) {
      String digest = TestPolicies.sha256(bytes);
      versions.put(ORG + " " + digest, bytes);
      var json = (JsonObject) OffJson.parse(bytes).value();
      stored.add(
          ORG
              + " "
              + ((JsonString) json.get("id").orElseThrow()).value()
              + " "
              + ((JsonString) json.get("version").orElseThrow()).value());
      return digest;
    }

    @Override
    public Optional<byte[]> base(String organisation, String digest) {
      if (down) {
        throw new StoreUnavailableException(new java.sql.SQLException("down"));
      }
      return Optional.ofNullable(versions.get(organisation + " " + digest));
    }

    @Override
    public boolean versionStored(String organisation, String policyId, String version) {
      return stored.contains(organisation + " " + policyId + " " + version);
    }
  }

  private PolicyDrafts drafts(@Nullable FetchLocation ofcBase, Duration callTimeout) {
    Fetcher fetcher =
        new Fetcher(
            rules,
            host -> List.of(InetAddress.getLoopbackAddress()),
            Fetcher.MAX_BYTES,
            Fetcher.TIMEOUT);
    return new PolicyDrafts(store, rules, fetcher, ofcBase, supported, callTimeout);
  }

  private PolicyDrafts drafts() {
    return drafts(ofcBase(), PolicyDrafts.CALL_TIMEOUT);
  }

  private static FetchLocation ofcBase() {
    return FetchLocation.base("http://" + OFC_HOST + ":" + ofc.port() + "/ofc/", rules);
  }

  private static String url(String path) {
    return "http://" + KEYS + ":" + keys.port() + path;
  }

  private static String issuerUri(String path) {
    return "https://" + ISSUER_HOST + ":" + issuerHost.port() + path;
  }

  private static String def(String id) {
    return TestPolicies.definition(id);
  }

  /** A request issuer from a JWKS URL. */
  private static String jwksIssuer(String issuer, String url, @Nullable String kids, String defs) {
    return "{\"issuer\":\""
        + issuer
        + "\",\"keys\":{\"from\":\"jwks\""
        + (url.isEmpty() ? "" : ",\"url\":\"" + url + "\"")
        + (kids == null ? "" : ",\"kids\":" + kids)
        + "},\"allowedDefinitions\":["
        + defs
        + "]}";
  }

  private static String issuerFrom(String issuer, String from, String defs) {
    return "{\"issuer\":\""
        + issuer
        + "\",\"keys\":{\"from\":\""
        + from
        + "\"},\"allowedDefinitions\":["
        + defs
        + "]}";
  }

  private static byte[] request(String head, String... issuers) {
    return ("{" + head + ",\"trustedIssuers\":[" + String.join(",", issuers) + "]}")
        .getBytes(StandardCharsets.UTF_8);
  }

  private static String newPolicy(String version) {
    return "\"id\":\"" + P + "\",\"version\":\"" + version + "\"";
  }

  private DraftOutcome draft(byte[] body) throws InterruptedException {
    return drafts().draft(ORG, body);
  }

  private static DraftOutcome.Drafted drafted(DraftOutcome outcome) {
    assertThat(outcome).as(outcome.toString()).isInstanceOf(DraftOutcome.Drafted.class);
    return (DraftOutcome.Drafted) outcome;
  }

  private static List<DraftIssue> issues(DraftOutcome outcome) {
    assertThat(outcome).as(outcome.toString()).isInstanceOf(DraftOutcome.Failed.class);
    return ((DraftOutcome.Failed) outcome).issues();
  }

  private static TrustPolicy policy(DraftOutcome.Drafted drafted) {
    var read = TrustPolicy.read(drafted.policy());
    assertThat(read.violations()).isEmpty();
    return read.value();
  }

  private static JsonObject json(DraftOutcome.Drafted drafted) {
    return (JsonObject) OffJson.parse(drafted.policy()).value();
  }

  private static DraftNote note(String issuer, DraftNote.Code code, String kid) {
    return new DraftNote(issuer, code, kid, null, null);
  }

  // --- keys from a JWKS (AC-8, AC-11, AC-12, AC-13, AC-17, AC-18) -----------------------------

  @Test
  void takesTheUsableKeysAndNotesTheOthersInTheirOrder() throws Exception {
    String issuer = "https://a.example/issuer";
    keys.json(
        "/a/jwks.json",
        jwks(
            rsa("https://a.example/keys#rsa"),
            ec("https://a.example/keys#1", ",\"alg\":\"ES256\",\"use\":\"sig\",\"x5c\":[\"AA\"]"),
            "{" + DraftStubs.ecMembers() + "}",
            ec("urn:key:3", ""),
            ec("https://a.example/keys#4", ",\"alg\":\"ES384\""),
            ec("https://a.example/keys#5", ",\"use\":\"enc\""),
            "{\"kty\":\"EC\",\"crv\":\"P-256\",\"x\":\"AAAA\",\"y\":\"AAAA\"}",
            ec("https://a.example/keys#7", "")));

    DraftOutcome.Drafted drafted =
        drafted(
            draft(
                request(
                    newPolicy("1"),
                    jwksIssuer(
                        issuer,
                        url("/a/jwks.json"),
                        null,
                        def("https://defs.example/x") + "," + supportedDefinition))));

    TrustPolicy policy = policy(drafted);
    assertThat(policy.id()).isEqualTo(P);
    assertThat(policy.version()).isEqualTo("1");
    assertThat(policy.trustedIssuers()).hasSize(1);
    assertThat(policy.trustedIssuers().getFirst().keys())
        .extracting(k -> k.id())
        .containsExactly("https://a.example/keys#1", "https://a.example/keys#7");
    JsonObject key =
        (JsonObject)
            ((JsonObject)
                    ((org.openfitnessframework.off.core.json.JsonArray)
                            ((JsonObject)
                                    ((org.openfitnessframework.off.core.json.JsonArray)
                                            json(drafted).get("trustedIssuers").orElseThrow())
                                        .elements()
                                        .getFirst())
                                .get("keys")
                                .orElseThrow())
                        .elements()
                        .getFirst())
                .get("key")
                .orElseThrow();
    assertThat(key.members().keySet()).containsExactlyInAnyOrder("kty", "crv", "x", "y");
    assertThat(json(drafted).members().keySet())
        .containsExactlyInAnyOrder("specVersion", "type", "id", "version", "trustedIssuers");
    assertThat(drafted.keys()).isEqualTo(2);
    assertThat(drafted.diff()).isNull();
    assertThat(drafted.notes())
        .containsExactly(
            note(issuer, DraftNote.Code.KEY_NOT_P256, "https://a.example/keys#rsa"),
            new DraftNote(issuer, DraftNote.Code.KEY_NOT_P256, null, 6, null),
            new DraftNote(issuer, DraftNote.Code.KEY_WITHOUT_KID, null, 2, null),
            note(issuer, DraftNote.Code.KEY_KID_NOT_HTTPS, "urn:key:3"),
            note(issuer, DraftNote.Code.KEY_ALG_NOT_ES256, "https://a.example/keys#4"),
            note(issuer, DraftNote.Code.KEY_USE_NOT_SIG, "https://a.example/keys#5"),
            new DraftNote(
                issuer,
                DraftNote.Code.DEFINITION_NOT_SUPPORTED,
                null,
                null,
                policy.trustedIssuers().getFirst().allowedDefinitions().getFirst()));
  }

  @Test
  void takesExactlyTheListedKidsInJwksOrder() throws Exception {
    keys.json(
        "/kids.json",
        jwks(
            ec("https://k.example/1", ""),
            ec("https://k.example/2", ""),
            ec("https://k.example/3", "")));

    DraftOutcome.Drafted drafted =
        drafted(
            draft(
                request(
                    newPolicy("1"),
                    jwksIssuer(
                        "https://k.example/issuer",
                        url("/kids.json"),
                        "[\"https://k.example/3\",\"https://k.example/1\"]",
                        supportedDefinition))));

    assertThat(policy(drafted).trustedIssuers().getFirst().keys())
        .extracting(k -> k.id())
        .containsExactly("https://k.example/1", "https://k.example/3");
    assertThat(drafted.notes()).isEmpty();
  }

  @Test
  void aListedKidThatIsMissingOrNotUsableFails() throws Exception {
    String issuer = "https://k.example/issuer";
    keys.json(
        "/kids-missing.json", jwks(ec("https://k.example/1", ""), rsa("https://k.example/rsa")));

    List<DraftIssue> issues =
        issues(
            draft(
                request(
                    newPolicy("1"),
                    jwksIssuer(
                        issuer,
                        url("/kids-missing.json"),
                        "[\"https://k.example/rsa\",\"https://k.example/9\"]",
                        supportedDefinition))));

    assertThat(issues)
        .containsExactly(
            DraftIssue.withKid(issuer, DraftIssue.Code.KID_NOT_FOUND, "https://k.example/rsa"),
            DraftIssue.withKid(issuer, DraftIssue.Code.KID_NOT_FOUND, "https://k.example/9"));
  }

  @Test
  void aJwksWithoutUsableKeysFailsWithoutNotes() throws Exception {
    String issuer = "https://r.example/issuer";
    keys.json("/rsa-only.json", jwks(rsa("https://r.example/rsa")));

    DraftOutcome outcome =
        draft(
            request(
                newPolicy("1"),
                jwksIssuer(issuer, url("/rsa-only.json"), null, supportedDefinition)));

    assertThat(issues(outcome))
        .containsExactly(DraftIssue.of(issuer, DraftIssue.Code.NO_USABLE_KEY));
  }

  @Test
  void theIssuerUriIsTheDefaultJwksUrlWithoutItsFragment() throws Exception {
    String issuer = issuerUri("/frag/issuer#x");
    issuerHost.json("/frag/issuer", jwks(ec("https://f.example/1", "")));

    DraftOutcome.Drafted drafted =
        drafted(draft(request(newPolicy("1"), jwksIssuer(issuer, "", null, supportedDefinition))));

    assertThat(policy(drafted).trustedIssuers().getFirst().issuer()).isEqualTo(issuer);
    assertThat(issuerHost.count("/frag/issuer")).isEqualTo(1);
  }

  // --- failures (AC-19, AC-21) ----------------------------------------------------------------

  @Test
  void listsEveryIssueOfEveryIssuerAtOnce() throws Exception {
    keys.answer("/404.json", DraftStubs.Reply.status(404));
    keys.answer("/302.json", DraftStubs.Reply.status(302));
    keys.json("/invalid.json", "{\"keys\":{}}");
    keys.json("/not-json.json", "not json");
    keys.json(
        "/private.json",
        "{\"keys\":[" + ec("https://p.example/1", ",\"d\":\"private-member-test\"") + "]}");
    keys.json("/large.json", "{\"keys\":[],\"pad\":\"" + "x".repeat(Fetcher.MAX_BYTES) + "\"}");
    String unreachable = "http://" + KEYS + ":1/jwks.json";
    String refused = "https://public.example/jwks.json";

    List<DraftIssue> issues =
        issues(
            draft(
                request(
                    newPolicy("1"),
                    jwksIssuer("https://i1.example/", url("/404.json"), null, supportedDefinition),
                    jwksIssuer("https://i2.example/", url("/302.json"), null, supportedDefinition),
                    jwksIssuer(
                        "https://i3.example/", url("/invalid.json"), null, supportedDefinition),
                    jwksIssuer(
                        "https://i4.example/", url("/not-json.json"), null, supportedDefinition),
                    jwksIssuer(
                        "https://i5.example/", url("/private.json"), null, supportedDefinition),
                    jwksIssuer(
                        "https://i6.example/", url("/large.json"), null, supportedDefinition),
                    jwksIssuer("https://i7.example/", unreachable, null, supportedDefinition),
                    jwksIssuer("https://i8.example/", refused, null, supportedDefinition),
                    issuerFrom("https://i9.example/", "ofc", supportedDefinition))));

    assertThat(issues)
        .containsExactly(
            new DraftIssue(
                "https://i1.example/", DraftIssue.Code.JWKS_UNAVAILABLE, "status", 404, null),
            new DraftIssue(
                "https://i2.example/", DraftIssue.Code.JWKS_UNAVAILABLE, "status", 302, null),
            DraftIssue.of("https://i3.example/", DraftIssue.Code.JWKS_INVALID),
            DraftIssue.of("https://i4.example/", DraftIssue.Code.JWKS_INVALID),
            DraftIssue.of("https://i5.example/", DraftIssue.Code.JWKS_PRIVATE_KEY),
            DraftIssue.of("https://i6.example/", DraftIssue.Code.JWKS_TOO_LARGE),
            new DraftIssue(
                "https://i7.example/", DraftIssue.Code.JWKS_UNAVAILABLE, "connection", null, null),
            new DraftIssue(
                "https://i8.example/", DraftIssue.Code.JWKS_UNAVAILABLE, "refused", null, null),
            new DraftIssue(
                "https://i9.example/", DraftIssue.Code.OFC_UNAVAILABLE, "status", 404, null));
  }

  @Test
  void theSameKidTwiceFailsForEveryIssuerConcerned() throws Exception {
    keys.json("/shared.json", jwks(ec("https://s.example/1", ""), ec("https://s.example/2", "")));
    keys.json("/twice.json", jwks(ec("https://t.example/1", ""), ec("https://t.example/1", "")));
    int before = (int) keys.count("/shared.json");

    List<DraftIssue> issues =
        issues(
            draft(
                request(
                    newPolicy("1"),
                    jwksIssuer(
                        "https://a.example/", url("/shared.json"), null, supportedDefinition),
                    jwksIssuer(
                        "https://b.example/", url("/shared.json"), null, supportedDefinition),
                    jwksIssuer(
                        "https://c.example/", url("/twice.json"), null, supportedDefinition))));

    assertThat(issues)
        .containsExactly(
            DraftIssue.withKid(
                "https://a.example/", DraftIssue.Code.DUPLICATE_KID, "https://s.example/1"),
            DraftIssue.withKid(
                "https://a.example/", DraftIssue.Code.DUPLICATE_KID, "https://s.example/2"),
            DraftIssue.withKid(
                "https://b.example/", DraftIssue.Code.DUPLICATE_KID, "https://s.example/1"),
            DraftIssue.withKid(
                "https://b.example/", DraftIssue.Code.DUPLICATE_KID, "https://s.example/2"),
            DraftIssue.withKid(
                "https://c.example/", DraftIssue.Code.DUPLICATE_KID, "https://t.example/1"));
    assertThat(keys.count("/shared.json") - before).as("EC-2: fetched once").isEqualTo(1);
  }

  @Test
  void twoIssuersShareOneJwksWithDifferentKids() throws Exception {
    keys.json(
        "/shared2.json", jwks(ec("https://s2.example/1", ""), ec("https://s2.example/2", "")));
    long before = keys.count("/shared2.json");

    DraftOutcome.Drafted drafted =
        drafted(
            draft(
                request(
                    newPolicy("1"),
                    jwksIssuer(
                        "https://a.example/",
                        url("/shared2.json"),
                        "[\"https://s2.example/1\"]",
                        supportedDefinition),
                    jwksIssuer(
                        "https://b.example/",
                        url("/shared2.json"),
                        "[\"https://s2.example/2\"]",
                        supportedDefinition))));

    assertThat(policy(drafted).trustedIssuers())
        .extracting(i -> i.issuer())
        .containsExactly("https://a.example/", "https://b.example/");
    assertThat(keys.count("/shared2.json") - before).isEqualTo(1);
  }

  // --- base (AC-7, AC-10, AC-14, AC-15, EC-4, EC-5) -----------------------------------------

  @Test
  void buildsTheNextVersionFromABase() throws Exception {
    String a = "https://a.example/issuer";
    String b = "https://b.example/issuer";
    String c = "https://c.example/issuer";
    byte[] base =
        TestPolicies.policy(
            P,
            "1",
            List.of(TestPolicies.issuer(a), TestPolicies.issuer(b)),
            ",\"maxAssessmentAgeSeconds\":3600,\"evidenceAccess\":\"summary\","
                + "\"allowedCoverage\":[\"complete\"]");
    String digest = store.add(base);
    keys.json("/c.json", jwks(ec("https://c.example/keys#1", "")));

    DraftOutcome.Drafted drafted =
        drafted(
            draft(
                request(
                    "\"version\":\"2\",\"base\":\""
                        + digest
                        + "\",\"maxAssessmentAgeSeconds\":null,\"evidenceAccess\":\"summary\"",
                    issuerFrom(a, "base", def("https://defs.example/d1")),
                    jwksIssuer(c, url("/c.json"), null, supportedDefinition))));

    TrustPolicy policy = policy(drafted);
    assertThat(policy.id()).isEqualTo(P);
    assertThat(policy.version()).isEqualTo("2");
    assertThat(policy.trustedIssuers()).extracting(i -> i.issuer()).containsExactly(a, c);
    assertThat(policy.trustedIssuers().getFirst().keys())
        .as("AC-10: kept exactly as pinned")
        .isEqualTo(TrustPolicy.read(base).value().trustedIssuers().getFirst().keys());
    assertThat(json(drafted).members().keySet())
        .contains("evidenceAccess", "allowedCoverage")
        .doesNotContain("maxAssessmentAgeSeconds", "allowedMethods");
    PolicyDiff diff = Objects.requireNonNull(drafted.diff());
    assertThat(diff.oldDigest()).isEqualTo(digest);
    assertThat(diff.newDigest()).isEqualTo(TestPolicies.sha256(drafted.policy()));
    assertThat(diff.changes())
        .extracting(PolicyChange::location)
        .contains("version", "maxAssessmentAgeSeconds");
    assertThat(drafted.notes())
        .containsExactly(
            new DraftNote(
                a,
                DraftNote.Code.DEFINITION_NOT_SUPPORTED,
                null,
                null,
                policy.trustedIssuers().getFirst().allowedDefinitions().getFirst()));
  }

  @Test
  void aBaseIssuerFromItsJwksGetsTheCurrentKeysAndTheDiffShowsEachKey() throws Exception {
    String a = "https://a.example/issuer";
    String digest = store.add(TestPolicies.policy(P, "1"));
    keys.json("/rotated.json", jwks(ec(a + "#k2", "")));

    DraftOutcome.Drafted drafted =
        drafted(
            draft(
                request(
                    "\"version\":\"2\",\"base\":\"" + digest + "\"",
                    jwksIssuer(a, url("/rotated.json"), null, def("https://defs.example/d1")))));

    List<PolicyChange> keyChanges =
        Objects.requireNonNull(drafted.diff()).changes().stream()
            .filter(c -> c.location().contains(".keys"))
            .toList();
    assertThat(keyChanges)
        .extracting(PolicyChange::kind)
        .containsExactlyInAnyOrder(ChangeKind.ADDED, ChangeKind.REMOVED);
    assertThat(keyChanges)
        .extracting(PolicyChange::location)
        .anySatisfy(l -> assertThat(l).contains("#k2"))
        .anySatisfy(l -> assertThat(l).contains("#k1"));
  }

  @Test
  void notesAVersionInUseLast() throws Exception {
    String a = "https://a.example/issuer";
    String digest = store.add(TestPolicies.policy(P, "1"));

    DraftOutcome.Drafted drafted =
        drafted(
            draft(
                request(
                    "\"version\":\"1\",\"base\":\"" + digest + "\"",
                    issuerFrom(a, "base", supportedDefinition))));

    assertThat(drafted.notes()).containsExactly(DraftNote.versionInUse());
    assertThat(drafted.diff()).isNotNull();
  }

  @Test
  void aBaseOfAnotherOrganisationIsNotFoundAndNothingIsFetched() throws Exception {
    String digest = store.add(TestPolicies.policy(P, "1"));
    long before = keys.requests.size();

    DraftOutcome outcome =
        drafts()
            .draft(
                "org-b",
                request(
                    "\"version\":\"2\",\"base\":\"" + digest + "\"",
                    jwksIssuer("https://a.example/", url("/c.json"), null, supportedDefinition)));

    assertThat(outcome).isEqualTo(new DraftOutcome.BaseNotFound(1));
    assertThat(keys.requests).hasSize((int) before);
  }

  @Test
  void anIssuerMissingFromTheBaseAndAKidKeptTwiceFail() throws Exception {
    String a = "https://a.example/issuer";
    String digest = store.add(TestPolicies.policy(P, "1"));
    String keptJwk = TestPolicies.jwk(a + "#k1");
    keys.json(
        "/again.json", "{\"keys\":[" + keptJwk.replace("}", ",\"kid\":\"" + a + "#k1\"}") + "]}");

    List<DraftIssue> issues =
        issues(
            draft(
                request(
                    "\"version\":\"2\",\"base\":\"" + digest + "\"",
                    issuerFrom(a, "base", supportedDefinition),
                    jwksIssuer("https://x.example/", url("/again.json"), null, supportedDefinition),
                    issuerFrom("https://missing.example/", "base", supportedDefinition))));

    assertThat(issues)
        .containsExactly(
            DraftIssue.withKid(a, DraftIssue.Code.DUPLICATE_KID, a + "#k1"),
            DraftIssue.withKid("https://x.example/", DraftIssue.Code.DUPLICATE_KID, a + "#k1"),
            DraftIssue.of("https://missing.example/", DraftIssue.Code.NOT_IN_BASE));
  }

  @Test
  void aStoreOutageIsPassedOn() {
    store.down = true;

    org.assertj.core.api.Assertions.assertThatThrownBy(() ->
            draft(
                request(
                    "\"version\":\"2\",\"base\":\"" + "0".repeat(64) + "\"",
                    issuerFrom("https://a.example/", "base", supportedDefinition))))
        .isInstanceOf(StoreUnavailableException.class);
  }

  @Test
  void offCoreRefusesTheSameDefinitionTwice() throws Exception {
    keys.json("/dup-def.json", jwks(ec("https://d.example/1", "")));

    DraftOutcome outcome =
        draft(
            request(
                newPolicy("1"),
                jwksIssuer(
                    "https://d.example/",
                    url("/dup-def.json"),
                    null,
                    supportedDefinition + "," + supportedDefinition)));

    assertThat(outcome).isInstanceOf(DraftOutcome.PolicyInvalid.class);
    assertThat(((DraftOutcome.PolicyInvalid) outcome).violations())
        .allSatisfy(v -> assertThat(v.position()).isNull())
        .extracting(PolicyViolation::pointer)
        .anySatisfy(p -> assertThat(p).startsWith("/trustedIssuers/0/allowedDefinitions"));
  }

  // --- OFC directory (AC-9, EC-7) ------------------------------------------------------------

  private static String directory(String issuer, String kids, boolean truncated) {
    return "{\"items\":[{\"issuer\":\""
        + issuer
        + "\",\"jwksUrl\":\"https://elsewhere.example/jwks\",\"reportCount\":1,\"kids\":"
        + kids
        + ",\"kidsTruncated\":"
        + truncated
        + "}]}";
  }

  private static String directoryTarget(String issuer) {
    return "/ofc/v1/issuers?issuer=" + encode(issuer);
  }

  @Test
  void aListedOfcIssuerIsFetchedAtItsIssuerUriAndUnseenKeysAreNoted() throws Exception {
    String issuer = issuerUri("/ofc-a/issuer#main");
    String truncated = issuerUri("/ofc-b/issuer");
    ofc.json(
        directoryTarget(issuer), directory(issuer, "[{\"kid\":\"https://o.example/1\"}]", false));
    ofc.json(directoryTarget(truncated), directory(truncated, "[]", true));
    issuerHost.json(
        "/ofc-a/issuer", jwks(ec("https://o.example/1", ""), ec("https://o.example/2", "")));
    issuerHost.json("/ofc-b/issuer", jwks(ec("https://o.example/3", "")));

    DraftOutcome.Drafted drafted =
        drafted(
            draft(
                request(
                    newPolicy("1"),
                    issuerFrom(issuer, "ofc", supportedDefinition),
                    issuerFrom(truncated, "ofc", supportedDefinition))));

    assertThat(drafted.notes())
        .containsExactly(note(issuer, DraftNote.Code.KEY_NOT_SEEN_IN_OFC, "https://o.example/2"));
    assertThat(policy(drafted).trustedIssuers().get(1).keys()).hasSize(1);
    assertThat(ofc.requests).contains(directoryTarget(issuer));
  }

  @Test
  void theDirectoryMustAnswerWithItsJson() throws Exception {
    String down = "https://down.example/";
    String odd = "https://odd.example/";
    String empty = "https://empty.example/";
    ofc.answer(directoryTarget(down), DraftStubs.Reply.status(500));
    ofc.json(directoryTarget(odd), "{\"items\":[{\"issuer\":\"" + odd + "\"}]}");
    ofc.json(directoryTarget(empty), "{\"items\":[]}");

    List<DraftIssue> issues =
        issues(
            draft(
                request(
                    newPolicy("1"),
                    issuerFrom(down, "ofc", supportedDefinition),
                    issuerFrom(odd, "ofc", supportedDefinition),
                    issuerFrom(empty, "ofc", supportedDefinition))));

    assertThat(issues)
        .containsExactly(
            new DraftIssue(down, DraftIssue.Code.OFC_UNAVAILABLE, "status", 500, null),
            DraftIssue.of(odd, DraftIssue.Code.OFC_UNAVAILABLE),
            DraftIssue.of(empty, DraftIssue.Code.NOT_IN_OFC_DIRECTORY));
  }

  @Test
  void withoutAnOfcEveryOfcIssuerFails() throws Exception {
    DraftOutcome outcome =
        drafts(null, PolicyDrafts.CALL_TIMEOUT)
            .draft(
                ORG,
                request(
                    newPolicy("1"), issuerFrom("https://a.example/", "ofc", supportedDefinition)));

    assertThat(issues(outcome))
        .containsExactly(DraftIssue.of("https://a.example/", DraftIssue.Code.OFC_NOT_CONFIGURED));
  }

  // --- limits (AC-22 to AC-24) ---------------------------------------------------------------

  @Test
  void runsAtMostEightFetchesAtATime() throws Exception {
    List<String> issuers = new ArrayList<>();
    for (int i = 0; i < 20; i++) {
      keys.answer(
          "/slow/" + i,
          DraftStubs.Reply.json(jwks(ec("https://slow.example/" + i, ""))).delayed(150));
      issuers.add(
          jwksIssuer(
              "https://slow" + i + ".example/", url("/slow/" + i), null, supportedDefinition));
    }
    keys.inFlightPrefix = "/slow/";
    keys.maxInFlight.set(0);

    DraftOutcome.Drafted drafted =
        drafted(draft(request(newPolicy("1"), issuers.toArray(String[]::new))));

    assertThat(drafted.keys()).isEqualTo(20);
    assertThat(keys.maxInFlight.get()).isBetween(2, DraftFetches.PARALLEL);
  }

  @Test
  void aFetchStillOpenAtTheCallDeadlineIsATimeout() throws Exception {
    keys.answer(
        "/hang.json", DraftStubs.Reply.json(jwks(ec("https://h.example/1", ""))).delayed(4000));
    long start = System.nanoTime();

    DraftOutcome outcome =
        drafts(ofcBase(), Duration.ofMillis(300))
            .draft(
                ORG,
                request(
                    newPolicy("1"),
                    jwksIssuer("https://h.example/", url("/hang.json"), null, supportedDefinition),
                    issuerFrom("https://h2.example/", "ofc", supportedDefinition)));

    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));
    assertThat(issues(outcome))
        .contains(
            new DraftIssue(
                "https://h.example/", DraftIssue.Code.JWKS_UNAVAILABLE, "timeout", null, null));
  }

  @Test
  void theSameInputsGiveTheSameDraft() throws Exception {
    keys.json(
        "/same.json",
        jwks(
            ec("https://same.example/1", ""),
            rsa("https://same.example/r"),
            ec("https://same.example/2", "")));
    String digest = store.add(TestPolicies.policy(P, "1"));
    byte[] body =
        request(
            "\"version\":\"2\",\"base\":\"" + digest + "\"",
            jwksIssuer("https://same.example/", url("/same.json"), null, supportedDefinition),
            issuerFrom("https://a.example/issuer", "base", def("https://defs.example/d1")));

    DraftOutcome first = draft(body);
    DraftOutcome second = draft(body);

    assertThat(second).isEqualTo(first);
    assertThat(drafted(first).notes()).isNotEmpty();
  }

  // --- the request (AC-4 to AC-6) -------------------------------------------------------------

  private static List<DraftViolation> violations(DraftOutcome outcome) {
    assertThat(outcome).as(outcome.toString()).isInstanceOf(DraftOutcome.InvalidRequest.class);
    return ((DraftOutcome.InvalidRequest) outcome).violations();
  }

  private static DraftViolation v(String pointer, String code) {
    return new DraftViolation(pointer, code);
  }

  @Test
  void listsEveryRuleTheRequestBreaksAndFetchesNothing() throws Exception {
    long before = keys.requests.size();
    String body =
        "{\"version\":\"\",\"id\":\"not a uri\",\"base\":\"ABC\",\"extra\":1,"
            + "\"maxAssessmentAgeSeconds\":-1,\"allowedCoverage\":null,\"evidenceAccess\":3,"
            + "\"trustedIssuers\":["
            + "{\"issuer\":\"http://a.example/\",\"keys\":{\"from\":\"jwks\",\"url\":\"ftp://x/\"},"
            + "\"allowedDefinitions\":[]},"
            + "{\"issuer\":\"https://b.example/\",\"keys\":{\"from\":\"base\",\"kids\":[\"k\"]},"
            + "\"allowedDefinitions\":[{\"id\":\"d\",\"digest\":{\"algorithm\":\"sha-256\","
            + "\"value\":\"00\"}}],\"x\":true},"
            + "{\"issuer\":\"https://b.example/\",\"keys\":{\"from\":\"ofc\",\"url\":\"https://u/\","
            + "\"kids\":[\"a\",\"a\"]},\"allowedDefinitions\":["
            + supportedDefinition
            + "]},"
            + "{\"issuer\":\"https://c.example/\",\"keys\":{\"from\":\"jwks\","
            + "\"url\":\"https://user@c.example/\"},\"allowedDefinitions\":"
            + supportedDefinition
            + "},"
            + "{\"issuer\":\"https://d.example/\",\"keys\":{\"from\":\"mail\",\"kids\":[]}},"
            + "{\"issuer\":\"https://e.example/\",\"keys\":{\"from\":\"jwks\","
            + "\"url\":\"http://e.example/jwks\"},\"allowedDefinitions\":["
            + supportedDefinition
            + "]},"
            + "7]}";

    List<DraftViolation> violations = violations(draft(body.getBytes(StandardCharsets.UTF_8)));

    assertThat(violations)
        .contains(
            v("/extra", "UNKNOWN_MEMBER"),
            v("/version", "INVALID_VALUE"),
            v("/id", "INVALID_URI"),
            v("/base", "INVALID_VALUE"),
            v("/trustedIssuers/0/issuer", "HTTPS_REQUIRED"),
            v("/trustedIssuers/0/keys/url", "URL_NOT_ALLOWED"),
            v("/trustedIssuers/0/allowedDefinitions", "INVALID_VALUE"),
            v("/trustedIssuers/1/x", "UNKNOWN_MEMBER"),
            v("/trustedIssuers/1/keys/kids", "KIDS_WITH_BASE"),
            v("/trustedIssuers/1/allowedDefinitions/0/id", "INVALID_URI"),
            v("/trustedIssuers/1/allowedDefinitions/0/digest/value", "INVALID_DIGEST"),
            v("/trustedIssuers/2/issuer", "DUPLICATE_ISSUER"),
            v("/trustedIssuers/2/keys/url", "URL_WITHOUT_JWKS"),
            v("/trustedIssuers/2/keys/kids/1", "DUPLICATE_KID"),
            v("/trustedIssuers/3/keys/url", "URL_NOT_ALLOWED"),
            v("/trustedIssuers/3/allowedDefinitions", "WRONG_TYPE"),
            v("/trustedIssuers/4/keys/from", "INVALID_VALUE"),
            v("/trustedIssuers/4/keys/kids", "INVALID_VALUE"),
            v("/trustedIssuers/4/allowedDefinitions", "MISSING_MEMBER"),
            v("/trustedIssuers/5/keys/url", "URL_NOT_ALLOWED"),
            v("/trustedIssuers/6", "WRONG_TYPE"),
            v("/maxAssessmentAgeSeconds", "INVALID_DURATION"),
            v("/evidenceAccess", "WRONG_JSON_TYPE"));
    assertThat(violations).doesNotContain(v("/allowedCoverage", "WRONG_TYPE"));
    assertThat(keys.requests).hasSize((int) before);
  }

  @Test
  void readsOnlyAJsonObjectWithItsRequiredMembers() throws Exception {
    assertThat(violations(draft("[1]".getBytes(StandardCharsets.UTF_8))))
        .containsExactly(v("", "WRONG_TYPE"));
    assertThat(violations(draft("{\"a\":1,\"a\":2}".getBytes(StandardCharsets.UTF_8))))
        .extracting(DraftViolation::code)
        .containsOnly("INVALID_JSON");
    assertThat(violations(draft("{}".getBytes(StandardCharsets.UTF_8))))
        .containsExactly(
            v("/version", "MISSING_MEMBER"),
            v("/id", "MISSING_MEMBER"),
            v("/trustedIssuers", "MISSING_MEMBER"));
    assertThat(
            violations(
                draft(
                    "{\"version\":1,\"id\":2,\"base\":3,\"trustedIssuers\":{}}"
                        .getBytes(StandardCharsets.UTF_8))))
        .containsExactly(
            v("/version", "WRONG_TYPE"),
            v("/id", "WRONG_TYPE"),
            v("/base", "WRONG_TYPE"),
            v("/trustedIssuers", "WRONG_TYPE"));
    assertThat(violations(draft(request(newPolicy("1")))))
        .containsExactly(v("/trustedIssuers", "INVALID_VALUE"));
    assertThat(
            violations(
                draft(
                    request(
                        newPolicy("1"),
                        "{\"keys\":[],\"allowedDefinitions\":[" + supportedDefinition + "]}",
                        "{\"issuer\":7,\"keys\":{\"kids\":7,\"url\":7},\"allowedDefinitions\":7}"))))
        .contains(
            v("/trustedIssuers/0/issuer", "MISSING_MEMBER"),
            v("/trustedIssuers/0/keys", "WRONG_TYPE"),
            v("/trustedIssuers/1/issuer", "WRONG_TYPE"),
            v("/trustedIssuers/1/keys/from", "MISSING_MEMBER"),
            v("/trustedIssuers/1/keys/kids", "WRONG_TYPE"),
            v("/trustedIssuers/1/keys/url", "WRONG_TYPE"));
    List<String> many = new ArrayList<>();
    for (int i = 0; i <= DraftRequestReader.MAX_ISSUERS; i++) {
      many.add(issuerFrom("https://m" + i + ".example/", "jwks", supportedDefinition));
    }
    assertThat(violations(draft(request(newPolicy("1"), many.toArray(String[]::new)))))
        .containsExactly(v("/trustedIssuers", "INVALID_VALUE"));
    assertThat(
            violations(
                draft(
                    request(
                        "\"version\":\"1\",\"id\":\"" + P + "\"",
                        issuerFrom("https://b.example/", "base", supportedDefinition),
                        "{\"issuer\":\"https://c.example/\",\"allowedDefinitions\":["
                            + supportedDefinition
                            + "],\"keys\":{\"from\":7,\"kids\":[7]}}"))))
        .containsExactly(
            v("/trustedIssuers/0/keys/from", "BASE_REQUIRED"),
            v("/trustedIssuers/1/keys/from", "WRONG_TYPE"),
            v("/trustedIssuers/1/keys/kids/0", "WRONG_TYPE"));
  }

  /** Percent-encoding of every byte except the unreserved characters of RFC 3986. */
  private static String encode(String value) {
    return java.net.URLEncoder.encode(value, StandardCharsets.UTF_8)
        .replace("+", "%20")
        .replace("*", "%2A")
        .replace("%7E", "~");
  }
}
