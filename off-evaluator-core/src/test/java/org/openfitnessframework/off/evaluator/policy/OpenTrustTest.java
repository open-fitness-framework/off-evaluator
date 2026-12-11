package org.openfitnessframework.off.evaluator.policy;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.core.model.TrustPolicy;
import org.openfitnessframework.off.evaluator.evaluate.Appendix;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;
import org.openfitnessframework.off.evaluator.fetch.Fetcher;
import org.openfitnessframework.off.evaluator.policy.OpenTrust.Code;
import org.openfitnessframework.off.evaluator.policy.OpenTrust.Generation;
import org.openfitnessframework.off.evaluator.policy.OpenTrust.IssuerOutcome;
import org.openfitnessframework.off.evaluator.policy.OpenTrust.Note;
import org.openfitnessframework.off.evaluator.policy.OpenTrust.NoteCode;

/**
 * PROJ-12, AC-2 to AC-10, AC-25: the generator against issuer JWKS served over TLS by a stub whose
 * CA, certificate and keys are made at test time.
 */
class OpenTrustTest {

  private static final String HOST = "issuer.test";
  private static final Duration REMAINING = Duration.ofMinutes(2);
  private static final List<ArtifactRef> DEFINITIONS =
      List.of(
          new ArtifactRef("https://defs.example.org/b", new Digest(Digest.SHA_256, "b".repeat(64))),
          new ArtifactRef("https://defs.example.org/a", new Digest(Digest.SHA_256, "c".repeat(64))),
          new ArtifactRef("https://defs.example.org/a", new Digest(Digest.SHA_256, "a".repeat(64))),
          new ArtifactRef(
              "https://defs.example.org/b", new Digest(Digest.SHA_256, "b".repeat(64))));

  @TempDir static Path dir;

  private static DraftStubs.TlsStub stub;
  private static FetchRules rules;

  @BeforeAll
  static void start() throws Exception {
    stub = DraftStubs.TlsStub.start(dir, HOST);
    rules = FetchRules.of(List.of(HOST), FetchRules.readCertificates(stub.caFile));
  }

  @AfterAll
  static void stop() {
    stub.close();
  }

  @BeforeEach
  void clear() {
    stub.answers.clear();
    stub.requests.clear();
  }

  private static OpenTrust openTrust(Duration keyTimeout) {
    Fetcher fetcher =
        new Fetcher(
            rules,
            host -> List.of(InetAddress.getLoopbackAddress()),
            Fetcher.MAX_BYTES,
            Fetcher.TIMEOUT);
    return new OpenTrust(rules, fetcher, keyTimeout);
  }

  private static Generation generate(List<String> issuers) throws InterruptedException {
    return openTrust(OpenTrust.KEY_TIMEOUT).generate(issuers, DEFINITIONS, REMAINING);
  }

  private static String issuer(String path) {
    return "https://" + HOST + ":" + stub.port() + path;
  }

  private static String kid(String name) {
    return "https://" + HOST + "/keys#" + name;
  }

  private static IssuerOutcome outcome(Generation generation, String issuer) {
    return generation.issuers().stream()
        .filter(o -> o.issuer().equals(issuer))
        .findFirst()
        .orElseThrow();
  }

  // --- the policy -------------------------------------------------------------------------------

  @Test
  void theVersionIsTheSha256OfTheContentWithoutIt() throws Exception {
    Appendix.IssuerKey key = Appendix.IssuerKey.of(kid("a1"));
    String issuer = issuer("/a");
    stub.json("/a", DraftStubs.jwks(key.jwk()));

    Generation generation = generate(List.of(issuer));

    // AC-9, AC-10: a known policy, written by hand in JCS form
    String content =
        "{\"id\":\"urn:ova:open-trust\",\"specVersion\":\"0.3-draft\",\"trustedIssuers\":[{"
            + "\"allowedDefinitions\":["
            + "{\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
            + "a".repeat(64)
            + "\"},\"id\":\"https://defs.example.org/a\"},"
            + "{\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
            + "c".repeat(64)
            + "\"},\"id\":\"https://defs.example.org/a\"},"
            + "{\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
            + "b".repeat(64)
            + "\"},\"id\":\"https://defs.example.org/b\"}],"
            + "\"issuer\":\""
            + issuer
            + "\",\"keys\":[{\"algorithm\":\"ES256\",\"id\":\""
            + key.kid()
            + "\",\"key\":{\"crv\":\"P-256\",\"kty\":\"EC\",\"x\":\""
            + key.x()
            + "\",\"y\":\""
            + key.y()
            + "\"}}]}],\"type\":\"TrustPolicy\"";
    String version = sha256(content + "}");
    String whole = content + ",\"version\":\"" + version + "\"}";
    assertThat(generation).isInstanceOf(Generation.Policy.class);
    Generation.Policy policy = (Generation.Policy) generation;
    assertThat(policy.version()).isEqualTo(version);
    assertThat(new String(policy.bytes(), StandardCharsets.UTF_8)).isEqualTo(whole);
    assertThat(policy.ref())
        .isEqualTo(new ArtifactRef(OpenTrust.POLICY_ID, new Digest(Digest.SHA_256, sha256(whole))));
    assertThat(policy.keys()).isEqualTo(1);
    assertThat(TrustPolicy.read(policy.bytes()).isValid()).isTrue();
    assertThat(policy.issuers()).containsExactly(new IssuerOutcome(issuer, 1, null, null));
    assertThat(policy.notes()).isEmpty();
  }

  @Test
  void sameIssuersAndKeysGiveTheSameBytesWhateverTheOrder() throws Exception {
    Appendix.IssuerKey a = Appendix.IssuerKey.of(kid("s1"));
    Appendix.IssuerKey b = Appendix.IssuerKey.of(kid("s2"));
    Appendix.IssuerKey c = Appendix.IssuerKey.of(kid("s3"));
    stub.json("/s/b", DraftStubs.jwks(b.jwk(), c.jwk()));
    stub.json("/s/a", DraftStubs.jwks(a.jwk()));

    Generation first = generate(List.of(issuer("/s/b"), issuer("/s/a")));
    Generation second = generate(List.of(issuer("/s/a"), issuer("/s/b"), issuer("/s/a")));

    // AC-9, AC-18: sorted by issuer URI, keys in JWKS order
    assertThat(((Generation.Policy) first).bytes()).isEqualTo(((Generation.Policy) second).bytes());
    String text = new String(((Generation.Policy) first).bytes(), StandardCharsets.UTF_8);
    assertThat(text.indexOf(issuer("/s/a"))).isLessThan(text.indexOf(issuer("/s/b")));
    assertThat(text.indexOf(b.kid())).isLessThan(text.indexOf(c.kid()));
    assertThat(first.issuers())
        .extracting(IssuerOutcome::issuer)
        .containsExactly(issuer("/s/a"), issuer("/s/b"));
    assertThat(((Generation.Policy) first).keys()).isEqualTo(3);
    // EC-9: each issuer fetched once per generation
    assertThat(stub.count("/s/a")).isEqualTo(2);
  }

  @Test
  void issuersAreSortedByTheirBytes() {
    assertThat(OpenTrust.sortedDistinct(List.of("https://b/😀", "https://b/�", "a")))
        .containsExactly("a", "https://b/�", "https://b/😀");
  }

  // --- issuers left out ------------------------------------------------------------------------

  @Test
  void issuersThatAreNotHttpsAreLeftOutWithoutAFetch() throws Exception {
    Appendix.IssuerKey key = Appendix.IssuerKey.of(kid("h1"));
    stub.json("/h", DraftStubs.jwks(key.jwk()));

    Generation generation =
        generate(
            List.of(
                "http://" + HOST + ":" + stub.port() + "/h", "urn:example:issuer", issuer("/h")));

    // AC-3
    assertThat(outcome(generation, "http://" + HOST + ":" + stub.port() + "/h"))
        .isEqualTo(
            new IssuerOutcome(
                "http://" + HOST + ":" + stub.port() + "/h", null, Code.ISSUER_NOT_HTTPS, null));
    assertThat(outcome(generation, "urn:example:issuer").code()).isEqualTo(Code.ISSUER_NOT_HTTPS);
    assertThat(outcome(generation, issuer("/h")).trusted()).isTrue();
    assertThat(stub.requests).containsExactly("/h");
  }

  @Test
  void issuersWhoseKeysCannotBeUsedAreLeftOutAndTheOthersTrusted() throws Exception {
    Appendix.IssuerKey good = Appendix.IssuerKey.of(kid("g1"));
    stub.json("/good", DraftStubs.jwks(good.jwk()));
    stub.answer("/missing", DraftStubs.Reply.status(404));
    stub.answer("/moved", DraftStubs.Reply.status(302));
    stub.json("/large", "{\"keys\":[],\"pad\":\"" + "x".repeat(Fetcher.MAX_BYTES) + "\"}");
    stub.json("/invalid", "{\"keys\":{}}");
    stub.json(
        "/private",
        "{\"keys\":[{\"kty\":\"EC\",\"crv\":\"P-256\",\"x\":\"a\",\"y\":\"b\",\"d\":\"c\"}]}");
    // EC-1: only RSA keys
    stub.json("/rsa", DraftStubs.jwks(DraftStubs.rsa(kid("r1")), DraftStubs.rsa(kid("r2"))));
    String closed = "https://" + HOST + ":1/closed";
    String userInfo = "https://someone@" + HOST + ":" + stub.port() + "/good";

    Generation generation =
        generate(
            List.of(
                issuer("/good"),
                issuer("/missing"),
                issuer("/moved"),
                issuer("/large"),
                issuer("/invalid"),
                issuer("/private"),
                issuer("/rsa"),
                closed,
                userInfo));

    // AC-5, EC-8
    assertThat(outcome(generation, issuer("/good")))
        .isEqualTo(new IssuerOutcome(issuer("/good"), 1, null, null));
    assertThat(outcome(generation, issuer("/missing")))
        .isEqualTo(new IssuerOutcome(issuer("/missing"), null, Code.JWKS_UNAVAILABLE, "status"));
    assertThat(outcome(generation, issuer("/moved")))
        .isEqualTo(new IssuerOutcome(issuer("/moved"), null, Code.JWKS_UNAVAILABLE, "status"));
    assertThat(outcome(generation, issuer("/large")).code()).isEqualTo(Code.JWKS_TOO_LARGE);
    assertThat(outcome(generation, issuer("/invalid")).code()).isEqualTo(Code.JWKS_INVALID);
    assertThat(outcome(generation, issuer("/private")).code()).isEqualTo(Code.JWKS_PRIVATE_KEY);
    assertThat(outcome(generation, issuer("/rsa")).code()).isEqualTo(Code.NO_USABLE_KEY);
    assertThat(outcome(generation, closed))
        .isEqualTo(new IssuerOutcome(closed, null, Code.JWKS_UNAVAILABLE, "connection"));
    assertThat(outcome(generation, userInfo).code())
        .isIn(Code.JWKS_UNAVAILABLE, Code.ISSUER_NOT_HTTPS);
    assertThat(generation.notes())
        .containsExactly(
            new Note(issuer("/rsa"), NoteCode.KEY_NOT_P256, kid("r1"), null),
            new Note(issuer("/rsa"), NoteCode.KEY_NOT_P256, kid("r2"), null));
    Generation.Policy policy = (Generation.Policy) generation;
    String text = new String(policy.bytes(), StandardCharsets.UTF_8);
    assertThat(text).contains(issuer("/good")).doesNotContain(issuer("/rsa"));
    assertThat(TrustPolicy.read(policy.bytes()).value().trustedIssuers()).hasSize(1);
  }

  @Test
  void keysLeftOutGetNotesAsInDrafts() throws Exception {
    Appendix.IssuerKey good = Appendix.IssuerKey.of(kid("n1"));
    stub.json(
        "/notes",
        DraftStubs.jwks(
            "{" + DraftStubs.ecMembers() + "}",
            DraftStubs.ec("urn:example:key", ""),
            DraftStubs.ec(kid("n2"), ",\"alg\":\"ES384\""),
            DraftStubs.ec(kid("n3"), ",\"use\":\"enc\""),
            good.jwk()));

    Generation generation = generate(List.of(issuer("/notes")));

    // AC-4
    assertThat(outcome(generation, issuer("/notes")).keys()).isEqualTo(1);
    assertThat(generation.notes())
        .containsExactly(
            new Note(issuer("/notes"), NoteCode.KEY_WITHOUT_KID, null, 0),
            new Note(issuer("/notes"), NoteCode.KEY_KID_NOT_HTTPS, "urn:example:key", null),
            new Note(issuer("/notes"), NoteCode.KEY_ALG_NOT_ES256, kid("n2"), null),
            new Note(issuer("/notes"), NoteCode.KEY_USE_NOT_SIG, kid("n3"), null));
  }

  @Test
  void aSharedKeyIdIsLeftOutForEveryIssuerConcerned() throws Exception {
    Appendix.IssuerKey shared = Appendix.IssuerKey.of(kid("shared"));
    Appendix.IssuerKey own = Appendix.IssuerKey.of(kid("own"));
    Appendix.IssuerKey twice = Appendix.IssuerKey.of(kid("twice"));
    Appendix.IssuerKey single = Appendix.IssuerKey.of(kid("single"));
    stub.json("/d/one", DraftStubs.jwks(shared.jwk(), own.jwk()));
    stub.json("/d/two", DraftStubs.jwks(Appendix.IssuerKey.of(kid("shared")).jwk()));
    stub.json(
        "/d/three",
        DraftStubs.jwks(twice.jwk(), Appendix.IssuerKey.of(kid("twice")).jwk(), single.jwk()));

    Generation generation =
        generate(List.of(issuer("/d/one"), issuer("/d/two"), issuer("/d/three")));

    // AC-6: across issuers and within one JWKS
    assertThat(outcome(generation, issuer("/d/one")).keys()).isEqualTo(1);
    assertThat(outcome(generation, issuer("/d/two")).code()).isEqualTo(Code.NO_USABLE_KEY);
    assertThat(outcome(generation, issuer("/d/three")).keys()).isEqualTo(1);
    assertThat(generation.notes())
        .containsExactly(
            new Note(issuer("/d/one"), NoteCode.DUPLICATE_KID, kid("shared"), null),
            new Note(issuer("/d/three"), NoteCode.DUPLICATE_KID, kid("twice"), null),
            new Note(issuer("/d/two"), NoteCode.DUPLICATE_KID, kid("shared"), null));
    String text = new String(((Generation.Policy) generation).bytes(), StandardCharsets.UTF_8);
    assertThat(text).contains(own.kid(), single.kid()).doesNotContain(kid("shared"), kid("twice"));
  }

  @Test
  void issuersDifferingOnlyInTheFragmentShareOneFetchAndAreLeftOut() throws Exception {
    stub.json("/frag", DraftStubs.jwks(Appendix.IssuerKey.of(kid("f1")).jwk()));

    Generation generation =
        generate(List.of(issuer("/frag#one"), issuer("/frag#two"), issuer("/frag#one")));

    // EC-3, EC-9
    assertThat(stub.count("/frag")).isEqualTo(1);
    assertThat(generation).isInstanceOf(Generation.NoIssuer.class);
    assertThat(generation.issuers())
        .containsExactly(
            new IssuerOutcome(issuer("/frag#one"), null, Code.NO_USABLE_KEY, null),
            new IssuerOutcome(issuer("/frag#two"), null, Code.NO_USABLE_KEY, null));
    assertThat(generation.notes()).extracting(Note::code).containsOnly(NoteCode.DUPLICATE_KID);
  }

  @Test
  void noIssuerLeavesNoPolicy() throws Exception {
    // AC-8, EC-2
    Generation none = generate(List.of());
    assertThat(none).isInstanceOf(Generation.NoIssuer.class);
    assertThat(none.issuers()).isEmpty();
    assertThat(stub.requests).isEmpty();
  }

  // --- time and parallelism --------------------------------------------------------------------

  @Test
  void keyFetchingEndsAtItsDeadline() throws Exception {
    stub.json("/fast", DraftStubs.jwks(Appendix.IssuerKey.of(kid("t1")).jwk()));
    stub.answer(
        "/slow",
        DraftStubs.Reply.json(DraftStubs.jwks(Appendix.IssuerKey.of(kid("t2")).jwk()))
            .delayed(3_000));

    long start = System.nanoTime();
    Generation byTimeout =
        openTrust(Duration.ofMillis(500))
            .generate(List.of(issuer("/fast"), issuer("/slow")), DEFINITIONS, REMAINING);
    Duration took = Duration.ofNanos(System.nanoTime() - start);

    // AC-7: the fetch still open counts as a timeout; the others are used
    assertThat(outcome(byTimeout, issuer("/slow")))
        .isEqualTo(new IssuerOutcome(issuer("/slow"), null, Code.JWKS_UNAVAILABLE, "timeout"));
    assertThat(outcome(byTimeout, issuer("/fast")).trusted()).isTrue();
    assertThat(took).isLessThan(Duration.ofMillis(2_500));

    // the build's deadline passes first
    Generation byDeadline =
        openTrust(OpenTrust.KEY_TIMEOUT)
            .generate(List.of(issuer("/slow")), DEFINITIONS, Duration.ofMillis(300));
    assertThat(outcome(byDeadline, issuer("/slow")).cause()).isEqualTo("timeout");
    Generation passed =
        openTrust(OpenTrust.KEY_TIMEOUT)
            .generate(List.of(issuer("/fast")), DEFINITIONS, Duration.ofSeconds(-1));
    assertThat(outcome(passed, issuer("/fast")).cause()).isEqualTo("timeout");
  }

  @Test
  void atMostEightFetchesRunAtTheSameTime() throws Exception {
    List<String> issuers = new ArrayList<>();
    for (int n = 0; n < 12; n++) {
      stub.answer(
          "/p/" + n,
          DraftStubs.Reply.json(DraftStubs.jwks(Appendix.IssuerKey.of(kid("p" + n)).jwk()))
              .delayed(150));
      issuers.add(issuer("/p/" + n));
    }
    stub.maxInFlight.set(0);
    stub.inFlightPrefix = "/p/";

    Generation generation = generate(issuers);

    // AC-3
    assertThat(((Generation.Policy) generation).keys()).isEqualTo(12);
    assertThat(stub.maxInFlight.get()).isBetween(2, 8);
    stub.inFlightPrefix = "\u0000none";
  }

  private static String sha256(String text) throws Exception {
    return HexFormat.of()
        .formatHex(
            MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
  }
}
