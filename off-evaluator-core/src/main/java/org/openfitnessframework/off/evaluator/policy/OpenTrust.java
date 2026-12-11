package org.openfitnessframework.off.evaluator.policy;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.TrustPolicy;
import org.openfitnessframework.off.core.value.Uris;
import org.openfitnessframework.off.evaluator.Specification;
import org.openfitnessframework.off.evaluator.fetch.FetchFailure;
import org.openfitnessframework.off.evaluator.fetch.FetchLocation;
import org.openfitnessframework.off.evaluator.fetch.FetchResult;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;
import org.openfitnessframework.off.evaluator.fetch.Fetcher;
import org.openfitnessframework.off.evaluator.fetch.HostResolver;
import org.openfitnessframework.off.evaluator.observe.CoreMetrics;

/**
 * Generates the open-trust policy from the issuers of a build's pinned reports (PROJ-12, AC-2 to
 * AC-10): each issuer's JWKS is fetched at its {@code https} issuer URI with PROJ-8's controls and
 * read with PROJ-8's key rules; an issuer whose keys cannot be used is left out with one code, and
 * the others are trusted for the profile's definitions. Stores nothing. Thread-safe.
 */
public final class OpenTrust {

  /** The {@code id} of every generated policy (AC-9). */
  public static final String POLICY_ID = "urn:ova:open-trust";

  /** Most time for fetching the keys of one build (AC-7). */
  public static final Duration KEY_TIMEOUT = PolicyDrafts.CALL_TIMEOUT;

  /** The specification version of a generated policy. */
  static final String SPEC_VERSION = Specification.version();

  /** Why an issuer is left out of the policy (AC-3, AC-5, AC-6). */
  public enum Code {
    /** The issuer URI is not an absolute {@code https} URI; nothing was fetched. */
    ISSUER_NOT_HTTPS,
    /** The JWKS could not be fetched; with a {@code cause}. */
    JWKS_UNAVAILABLE,
    /** The JWKS is larger than 256 KiB. */
    JWKS_TOO_LARGE,
    /** The JWKS is not a JSON object with a {@code keys} array of objects. */
    JWKS_INVALID,
    /** A key of the JWKS has a private member; the whole JWKS is refused. */
    JWKS_PRIVATE_KEY,
    /** No usable key is left. */
    NO_USABLE_KEY
  }

  /** The code of a key left out (AC-4, AC-6). */
  public enum NoteCode {
    /** Not a public EC key on P-256 that off-core accepts. */
    KEY_NOT_P256,
    /** No {@code kid}. */
    KEY_WITHOUT_KID,
    /** A {@code kid} that is not an absolute {@code https} URI. */
    KEY_KID_NOT_HTTPS,
    /** {@code alg} other than {@code ES256}. */
    KEY_ALG_NOT_ES256,
    /** {@code use} other than {@code sig}. */
    KEY_USE_NOT_SIG,
    /** A {@code kid} that another usable key also has, in this or another issuer's JWKS. */
    DUPLICATE_KID
  }

  /**
   * What happened to one issuer considered.
   *
   * @param issuer the issuer URI as listed
   * @param keys the number of keys taken for a trusted issuer; {@code null} if left out
   * @param code why it was left out; {@code null} if trusted
   * @param cause for {@link Code#JWKS_UNAVAILABLE}: {@code timeout}, {@code connection}, {@code
   *     refused} or {@code status}; otherwise {@code null}
   */
  public record IssuerOutcome(
      String issuer, @Nullable Integer keys, @Nullable Code code, @Nullable String cause) {
    /** Checks that it is either trusted or left out. */
    public IssuerOutcome {
      Objects.requireNonNull(issuer, "issuer");
      if ((keys == null) == (code == null)) {
        throw new IllegalArgumentException("trusted with keys or left out with a code");
      }
    }

    /**
     * Whether the issuer is in the policy.
     *
     * @return {@code true} if trusted
     */
    public boolean trusted() {
      return code == null;
    }
  }

  /**
   * A key left out.
   *
   * @param issuer the issuer whose JWKS has the key
   * @param code why
   * @param kid the key's {@code kid}, when it has a string one
   * @param position the key's position in the JWKS {@code keys} array (from 0), when it has none
   */
  public record Note(
      String issuer, NoteCode code, @Nullable String kid, @Nullable Integer position) {
    /** Checks that nothing is missing. */
    public Note {
      Objects.requireNonNull(issuer, "issuer");
      Objects.requireNonNull(code, "code");
    }
  }

  /** The end of generating. */
  public sealed interface Generation {

    /**
     * Every issuer considered with its outcome, sorted by URI.
     *
     * @return the issuers
     */
    List<IssuerOutcome> issuers();

    /**
     * The keys left out, by issuer, then code, then JWKS order.
     *
     * @return the notes
     */
    List<Note> notes();

    /**
     * A policy that trusts at least one issuer.
     *
     * @param bytes the policy's JCS bytes, with {@code version}
     * @param ref {@code urn:ova:open-trust} and the SHA-256 of the bytes
     * @param version the content's SHA-256 (AC-10)
     * @param issuers every issuer considered, sorted by URI
     * @param notes the keys left out
     * @param keys the number of keys in the policy
     */
    // the bytes are only read
    @SuppressWarnings("ArrayRecordComponent")
    record Policy(
        byte[] bytes,
        ArtifactRef ref,
        String version,
        List<IssuerOutcome> issuers,
        List<Note> notes,
        int keys)
        implements Generation {
      /** Copies the lists. */
      public Policy {
        Objects.requireNonNull(bytes, "bytes");
        Objects.requireNonNull(ref, "ref");
        Objects.requireNonNull(version, "version");
        issuers = List.copyOf(issuers);
        notes = List.copyOf(notes);
      }
    }

    /**
     * No issuer is left (AC-8): there is no policy.
     *
     * @param issuers every issuer considered, sorted by URI, each with its code
     * @param notes the keys left out
     */
    record NoIssuer(List<IssuerOutcome> issuers, List<Note> notes) implements Generation {
      /** Copies the lists. */
      public NoIssuer {
        issuers = List.copyOf(issuers);
        notes = List.copyOf(notes);
      }
    }
  }

  private final FetchRules rules;
  private final Fetcher fetcher;
  private final Duration keyTimeout;

  /**
   * Creates the generator with PROJ-8's limits: 256 KiB and 5 s per fetch, 30 s for all keys.
   *
   * @param rules the fetch rules ({@code OVA_FETCH_ALLOWED_HOSTS}, {@code OVA_FETCH_CA_FILE})
   * @param resolver resolves host names
   */
  public OpenTrust(FetchRules rules, HostResolver resolver) {
    this(rules, new Fetcher(rules, resolver, Fetcher.MAX_BYTES, Fetcher.TIMEOUT), KEY_TIMEOUT);
  }

  OpenTrust(FetchRules rules, Fetcher fetcher, Duration keyTimeout) {
    this.rules = Objects.requireNonNull(rules, "rules");
    this.fetcher = Objects.requireNonNull(fetcher, "fetcher");
    this.keyTimeout = Objects.requireNonNull(keyTimeout, "keyTimeout");
  }

  /**
   * Generates the policy.
   *
   * @param listed the distinct issuers listed for the pinned reports, in any order
   * @param definitions the distinct definitions of the profile's requirements, in any order
   * @param remaining the time left until the build's deadline; key fetching ends at the earlier of
   *     that and 30 s (AC-7)
   * @return the policy, or that no issuer is left
   * @throws InterruptedException if the calling thread is interrupted
   */
  public Generation generate(List<String> listed, List<ArtifactRef> definitions, Duration remaining)
      throws InterruptedException {
    List<String> issuers = sortedDistinct(listed);
    List<Work> work = new ArrayList<>();
    for (String issuer : issuers) {
      work.add(new Work(issuer));
    }
    Duration limit = remaining.compareTo(keyTimeout) < 0 ? remaining : keyTimeout;
    long deadline = System.nanoTime() + Math.max(0, limit.toNanos());
    try (DraftFetches fetches =
        new DraftFetches(
            fetcher, deadline, null, CoreMetrics.NONE, DraftFetches.OPEN_TRUST_EVENT)) {
      for (Work w : work) {
        if (!Uris.checkHttps(w.issuer, "").isValid()) {
          w.leftOut(Code.ISSUER_NOT_HTTPS, null);
        } else if (FetchLocation.namedProblem(w.issuer, rules).isPresent()) {
          // e.g. user information in the URI: the fetch rules refuse it
          w.leftOut(Code.JWKS_UNAVAILABLE, DraftCause.REFUSED);
        } else {
          // AC-3: at the issuer URI without its fragment; one fetch per URL
          FetchLocation location = FetchLocation.named(w.issuer, rules);
          w.location = location;
          fetches.start(location, DraftFetches.JWKS);
        }
      }
      for (Work w : work) {
        FetchLocation location = w.location;
        if (location != null) {
          w.keys(fetches.result(location));
        }
      }
    }
    duplicateKids(work);

    List<IssuerOutcome> outcomes = new ArrayList<>();
    List<Note> notes = new ArrayList<>();
    List<JsonValue> trusted = new ArrayList<>();
    List<JsonValue> refs = new ArrayList<>();
    for (ArtifactRef ref : sortedDefinitions(definitions)) {
      refs.add(ref.toJson());
    }
    int keys = 0;
    for (Work w : work) {
      if (w.code == null && w.taken.isEmpty()) {
        w.leftOut(Code.NO_USABLE_KEY, null);
      }
      Code code = w.code;
      if (code == null) {
        outcomes.add(new IssuerOutcome(w.issuer, w.taken.size(), null, null));
        Map<String, JsonValue> issuer = new LinkedHashMap<>();
        issuer.put("issuer", new JsonString(w.issuer));
        issuer.put("keys", new JsonArray(new ArrayList<>(w.taken.values())));
        issuer.put("allowedDefinitions", new JsonArray(refs));
        trusted.add(new JsonObject(issuer));
        keys += w.taken.size();
      } else {
        outcomes.add(new IssuerOutcome(w.issuer, null, code, w.cause));
      }
      List<Note> own = new ArrayList<>(w.notes);
      // stable: keys of one code stay in JWKS order
      own.sort(Comparator.comparing(Note::code));
      notes.addAll(own);
    }
    if (trusted.isEmpty()) {
      return new Generation.NoIssuer(outcomes, notes);
    }

    Map<String, JsonValue> policy = new LinkedHashMap<>();
    policy.put("specVersion", new JsonString(SPEC_VERSION));
    policy.put("type", new JsonString("TrustPolicy"));
    policy.put("id", new JsonString(POLICY_ID));
    policy.put("trustedIssuers", new JsonArray(trusted));
    // AC-10: the version is the SHA-256 of the JCS form without it
    String version = Digests.sha256(jcs(new JsonObject(policy))).value();
    policy.put("version", new JsonString(version));
    byte[] bytes = jcs(new JsonObject(policy));
    Validation<TrustPolicy> read = TrustPolicy.read(bytes);
    if (!read.isValid()) {
      throw new IllegalStateException(
          "off-core refused a generated policy: "
              + read.violations().stream().map(v -> v.code().name()).distinct().toList());
    }
    return new Generation.Policy(
        bytes, new ArtifactRef(POLICY_ID, Digests.sha256(bytes)), version, outcomes, notes, keys);
  }

  private static byte[] jcs(JsonObject object) {
    Validation<byte[]> written = Jcs.write(object);
    if (!written.isValid()) {
      throw new IllegalStateException("a generated policy cannot be written as JCS");
    }
    return written.value();
  }

  /** Distinct issuers sorted by their UTF-8 bytes (AC-9). */
  static List<String> sortedDistinct(List<String> issuers) {
    Set<String> distinct = new LinkedHashSet<>(issuers);
    List<String> sorted = new ArrayList<>(distinct);
    sorted.sort(OpenTrust::compareBytes);
    return sorted;
  }

  static int compareBytes(String a, String b) {
    return Arrays.compareUnsigned(
        a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
  }

  /** The distinct definitions sorted by {@code id}, then digest value (AC-9). */
  static List<ArtifactRef> sortedDefinitions(List<ArtifactRef> definitions) {
    Set<ArtifactRef> sorted =
        new TreeSet<>(
            Comparator.comparing(ArtifactRef::id, OpenTrust::compareBytes)
                .thenComparing((ArtifactRef r) -> r.digest().algorithm())
                .thenComparing((ArtifactRef r) -> r.digest().value()));
    sorted.addAll(definitions);
    return List.copyOf(sorted);
  }

  /** AC-6: a kid that the usable keys have more than once is left out for every issuer. */
  private static void duplicateKids(List<Work> work) {
    Map<String, Integer> counts = new LinkedHashMap<>();
    for (Work w : work) {
      for (String kid : w.usableKids) {
        counts.merge(kid, 1, Integer::sum);
      }
    }
    for (Work w : work) {
      for (String kid : new LinkedHashSet<>(w.usableKids)) {
        if (counts.getOrDefault(kid, 0) > 1) {
          w.taken.remove(kid);
          w.notes.add(new Note(w.issuer, NoteCode.DUPLICATE_KID, kid, null));
        }
      }
    }
  }

  /** The keys, notes and outcome of one issuer. */
  private static final class Work {
    final String issuer;
    final List<Note> notes = new ArrayList<>();
    final List<String> usableKids = new ArrayList<>();
    final Map<String, JsonValue> taken = new LinkedHashMap<>();
    @Nullable FetchLocation location;
    @Nullable Code code;
    @Nullable String cause;

    Work(String issuer) {
      this.issuer = issuer;
    }

    void leftOut(Code code, @Nullable String cause) {
      this.code = code;
      this.cause = cause;
    }

    void keys(FetchResult result) {
      if (result instanceof FetchResult.Failed failed
          && failed.failure() == FetchFailure.TOO_LARGE) {
        leftOut(Code.JWKS_TOO_LARGE, null);
        return;
      }
      switch (result) {
        case FetchResult.Failed failed -> {
          leftOut(Code.JWKS_UNAVAILABLE, DraftCause.of(failed.failure()));
          return;
        }
        case FetchResult.Fetched ok -> {
          if (ok.status() != 200) {
            leftOut(Code.JWKS_UNAVAILABLE, DraftCause.STATUS);
            return;
          }
          switch (DraftJwks.read(ok.body())) {
            case DraftJwks.Invalid i -> leftOut(Code.JWKS_INVALID, null);
            case DraftJwks.PrivateKey p -> leftOut(Code.JWKS_PRIVATE_KEY, null);
            case DraftJwks.Keys k -> select(k.keys());
          }
        }
      }
    }

    private void select(List<DraftJwks.Key> keys) {
      for (DraftJwks.Key key : keys) {
        DraftNote.Code leftOut = key.leftOut();
        if (leftOut != null) {
          NoteCode code = NoteCode.valueOf(leftOut.name());
          notes.add(
              key.kid() != null
                  ? new Note(issuer, code, key.kid(), null)
                  : new Note(issuer, code, null, key.position()));
          continue;
        }
        String kid = Objects.requireNonNull(key.kid());
        usableKids.add(kid);
        // a kid twice in one JWKS is counted twice and left out (AC-6)
        taken.putIfAbsent(kid, Objects.requireNonNull(key.policyKey()));
      }
    }
  }
}
