package org.openfitnessframework.off.evaluator.policy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.TrustPolicy;
import org.openfitnessframework.off.evaluator.Specification;
import org.openfitnessframework.off.evaluator.definition.Support;
import org.openfitnessframework.off.evaluator.definition.SupportedSet;
import org.openfitnessframework.off.evaluator.fetch.FetchFailure;
import org.openfitnessframework.off.evaluator.fetch.FetchLocation;
import org.openfitnessframework.off.evaluator.fetch.FetchResult;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;
import org.openfitnessframework.off.evaluator.fetch.Fetcher;
import org.openfitnessframework.off.evaluator.fetch.HostResolver;
import org.openfitnessframework.off.evaluator.observe.CoreMetrics;

/**
 * Builds the next version of an organisation's trust policy from the issuers an administrator picks
 * (PROJ-8): keys from a JWKS URL, the OFC issuer directory or the base version, notes on what to
 * check, and the diff against the base. Stores nothing; publishing stays {@code POST /v1/policies}.
 * Thread-safe.
 */
public final class PolicyDrafts {

  /** The specification version of a draft. */
  static final String SPEC_VERSION = Specification.version();

  /** Most time for one draft call (AC-23). */
  public static final Duration CALL_TIMEOUT = Duration.ofSeconds(30);

  /** Reads what a draft needs from the policy store. */
  public interface Store {
    /**
     * Reads a version of the organisation by digest, retired or not.
     *
     * @param organisation the organisation
     * @param digest SHA-256 of the bytes, lower-case hex
     * @return the exact bytes; empty if the organisation has no such version
     */
    Optional<byte[]> base(String organisation, String digest);

    /**
     * Tells whether the organisation stores a version with this {@code id} and {@code version},
     * retired or not.
     *
     * @param organisation the organisation
     * @param policyId the policy {@code id}
     * @param version the {@code version}
     * @return {@code true} if stored
     */
    boolean versionStored(String organisation, String policyId, String version);

    /**
     * The policy store as a draft's store.
     *
     * @param store the policy store
     * @return the adapter
     */
    static Store of(PolicyStore store) {
      Objects.requireNonNull(store, "store");
      return new Store() {
        @Override
        public Optional<byte[]> base(String organisation, String digest) {
          return store.readByDigest(organisation, digest).map(StoredPolicy::bytes);
        }

        @Override
        public boolean versionStored(String organisation, String policyId, String version) {
          return store.read(organisation, VersionRef.byVersion(policyId, version)).isPresent();
        }
      };
    }
  }

  private final Store store;
  private final FetchRules rules;
  private final Fetcher fetcher;
  private final @Nullable FetchLocation ofc;
  private final SupportedSet definitions;
  private final Duration callTimeout;
  private final CoreMetrics metrics;

  /**
   * Creates the drafts with the standard limits: 256 KiB and 5 s per fetch, 30 s per call.
   *
   * @param store the policy store
   * @param rules the fetch rules ({@code OVA_FETCH_ALLOWED_HOSTS}, {@code OVA_FETCH_CA_FILE})
   * @param resolver resolves host names
   * @param ofc the OFC base ({@code OVA_OFC_BASE_URL}); {@code null} for none
   * @param definitions this OVA's supported definitions (PROJ-7)
   */
  public PolicyDrafts(
      Store store,
      FetchRules rules,
      HostResolver resolver,
      @Nullable FetchLocation ofc,
      SupportedSet definitions) {
    this(store, rules, resolver, ofc, definitions, CoreMetrics.NONE);
  }

  /**
   * Creates the drafts with the standard limits and the metrics they report to (PROJ-13).
   *
   * @param store the policy store
   * @param rules the fetch rules ({@code OVA_FETCH_ALLOWED_HOSTS}, {@code OVA_FETCH_CA_FILE})
   * @param resolver resolves host names
   * @param ofc the OFC base ({@code OVA_OFC_BASE_URL}); {@code null} for none
   * @param definitions this OVA's supported definitions (PROJ-7)
   * @param metrics receives each draft fetch's source and result
   */
  public PolicyDrafts(
      Store store,
      FetchRules rules,
      HostResolver resolver,
      @Nullable FetchLocation ofc,
      SupportedSet definitions,
      CoreMetrics metrics) {
    this(
        store,
        rules,
        new Fetcher(rules, resolver, Fetcher.MAX_BYTES, Fetcher.TIMEOUT),
        ofc,
        definitions,
        CALL_TIMEOUT,
        metrics);
  }

  PolicyDrafts(
      Store store,
      FetchRules rules,
      Fetcher fetcher,
      @Nullable FetchLocation ofc,
      SupportedSet definitions,
      Duration callTimeout) {
    this(store, rules, fetcher, ofc, definitions, callTimeout, CoreMetrics.NONE);
  }

  PolicyDrafts(
      Store store,
      FetchRules rules,
      Fetcher fetcher,
      @Nullable FetchLocation ofc,
      SupportedSet definitions,
      Duration callTimeout,
      CoreMetrics metrics) {
    this.metrics = Objects.requireNonNull(metrics, "metrics");
    this.store = Objects.requireNonNull(store, "store");
    this.rules = Objects.requireNonNull(rules, "rules");
    this.fetcher = Objects.requireNonNull(fetcher, "fetcher");
    this.ofc = ofc;
    this.definitions = Objects.requireNonNull(definitions, "definitions");
    this.callTimeout = Objects.requireNonNull(callTimeout, "callTimeout");
  }

  /**
   * Builds a draft.
   *
   * @param organisation the caller's organisation
   * @param body the request body (JSON)
   * @return the outcome; nothing is stored in any case
   * @throws StoreUnavailableException if the policy store cannot be reached
   * @throws InterruptedException if the calling thread is interrupted
   */
  public DraftOutcome draft(String organisation, byte[] body) throws InterruptedException {
    return draft(organisation, body, null);
  }

  /**
   * Builds a draft and sends the request id with each lookup in the OFC's issuer directory, and
   * only there (PROJ-13, AC-9).
   *
   * @param organisation the caller's organisation
   * @param body the request body (JSON)
   * @param callId the request id of the call, {@code null} for none
   * @return the outcome; nothing is stored in any case
   * @throws StoreUnavailableException if the policy store cannot be reached
   * @throws InterruptedException if the calling thread is interrupted
   */
  public DraftOutcome draft(String organisation, byte[] body, @Nullable String callId)
      throws InterruptedException {
    DraftRequestReader.Reading reading = DraftRequestReader.read(body, rules);
    if (reading instanceof DraftRequestReader.Invalid invalid) {
      return new DraftOutcome.InvalidRequest(invalid.issuers(), invalid.violations());
    }
    DraftRequest request = ((DraftRequestReader.Valid) reading).request();
    int count = request.issuers().size();
    Base base = null;
    String baseDigest = request.base();
    if (baseDigest != null) {
      Optional<byte[]> bytes = store.base(organisation, baseDigest);
      if (bytes.isEmpty()) {
        return new DraftOutcome.BaseNotFound(count);
      }
      base = Base.of(bytes.get());
    }
    String requestId = request.id();
    String policyId = requestId != null ? requestId : Objects.requireNonNull(base).id();
    boolean versionInUse = store.versionStored(organisation, policyId, request.version());

    List<Work> work = new ArrayList<>();
    for (DraftRequest.Issuer issuer : request.issuers()) {
      work.add(new Work(issuer));
    }
    try (DraftFetches fetches =
        new DraftFetches(fetcher, System.nanoTime() + callTimeout.toNanos(), callId, metrics)) {
      FetchLocation directory = ofc;
      for (Work w : work) {
        switch (w.issuer.source()) {
          case JWKS -> fetches.start(jwks(w.issuer), DraftFetches.JWKS);
          case OFC -> {
            if (directory != null) {
              fetches.start(directory.issuers(w.issuer.issuer()), DraftFetches.DIRECTORY);
            }
          }
          case BASE -> {
            // nothing is fetched (AC-10)
          }
        }
      }
      for (Work w : work) {
        if (w.issuer.source() == DraftRequest.Source.OFC) {
          if (directory == null) {
            w.issue(DraftIssue.Code.OFC_NOT_CONFIGURED);
          } else {
            w.directory(fetches.result(directory.issuers(w.issuer.issuer())));
            if (w.listed != null) {
              fetches.start(jwks(w.issuer), DraftFetches.JWKS);
            }
          }
        }
      }
      for (Work w : work) {
        switch (w.issuer.source()) {
          case JWKS -> w.keys(fetches.result(jwks(w.issuer)));
          case OFC -> {
            if (w.listed != null) {
              w.keys(fetches.result(jwks(w.issuer)));
            }
          }
          case BASE -> w.base(Objects.requireNonNull(base));
        }
      }
    }
    duplicateKids(work);
    List<DraftIssue> issues = new ArrayList<>();
    for (Work w : work) {
      w.issues.sort(Comparator.comparing(DraftIssue::code));
      issues.addAll(w.issues);
    }
    if (!issues.isEmpty()) {
      return new DraftOutcome.Failed(count, issues);
    }
    return assemble(request, policyId, base, work, versionInUse);
  }

  private DraftOutcome assemble(
      DraftRequest request,
      String policyId,
      @Nullable Base base,
      List<Work> work,
      boolean versionInUse) {
    Map<String, JsonValue> policy = new LinkedHashMap<>();
    policy.put("specVersion", new JsonString(SPEC_VERSION));
    policy.put("type", new JsonString("TrustPolicy"));
    policy.put("id", new JsonString(policyId));
    policy.put("version", new JsonString(request.version()));
    List<JsonValue> issuers = new ArrayList<>();
    List<DraftNote> notes = new ArrayList<>();
    int keys = 0;
    for (Work w : work) {
      Map<String, JsonValue> issuer = new LinkedHashMap<>();
      issuer.put("issuer", new JsonString(w.issuer.issuer()));
      issuer.put("keys", new JsonArray(w.taken));
      List<JsonValue> refs = new ArrayList<>();
      for (ArtifactRef ref : w.issuer.allowedDefinitions()) {
        refs.add(ref.toJson());
      }
      issuer.put("allowedDefinitions", new JsonArray(refs));
      issuers.add(new JsonObject(issuer));
      keys += w.taken.size();
      notes.addAll(w.notes(definitions));
    }
    policy.put("trustedIssuers", new JsonArray(issuers));
    for (String member : DraftRequest.POLICY_WIDE) {
      Optional<JsonValue> stated = request.policyWide().get(member);
      if (stated != null) {
        stated.ifPresent(value -> policy.put(member, value));
      } else if (base != null) {
        base.json().get(member).ifPresent(value -> policy.put(member, value));
      }
    }
    if (versionInUse) {
      notes.add(DraftNote.versionInUse());
    }
    int count = work.size();
    Validation<byte[]> written = Jcs.write(new JsonObject(policy));
    if (!written.isValid()) {
      return new DraftOutcome.PolicyInvalid(count, withoutPositions(written.violations()));
    }
    byte[] bytes = written.value();
    Validation<TrustPolicy> read = TrustPolicy.read(bytes);
    if (!read.isValid()) {
      return new DraftOutcome.PolicyInvalid(count, withoutPositions(read.violations()));
    }
    PolicyDiff diff = null;
    if (base != null) {
      DiffResult result = PolicyDiffer.diff(base.bytes(), bytes);
      if (!(result instanceof DiffResult.Compared compared)) {
        throw new IllegalStateException("a stored base and a valid draft cannot be compared");
      }
      diff = compared.diff();
    }
    return new DraftOutcome.Drafted(count, bytes, keys, notes, diff);
  }

  /** Positions would point into bytes the caller never sees. */
  private static List<PolicyViolation> withoutPositions(
      List<org.openfitnessframework.off.core.Violation> violations) {
    List<PolicyViolation> list = new ArrayList<>();
    for (PolicyViolation v : PolicyViolation.of(violations)) {
      list.add(new PolicyViolation(v.pointer(), v.code()));
    }
    return list;
  }

  /** Every {@code kid} the draft would take more than once, for each issuer concerned (AC-19). */
  private static void duplicateKids(List<Work> work) {
    Map<String, Integer> counts = new LinkedHashMap<>();
    for (Work w : work) {
      for (String kid : w.kids) {
        counts.merge(kid, 1, Integer::sum);
      }
    }
    for (Work w : work) {
      for (String kid : new LinkedHashSet<>(w.kids)) {
        if (counts.getOrDefault(kid, 0) > 1) {
          w.issues.add(DraftIssue.withKid(w.issuer.issuer(), DraftIssue.Code.DUPLICATE_KID, kid));
        }
      }
    }
  }

  private static FetchLocation jwks(DraftRequest.Issuer issuer) {
    return Objects.requireNonNull(issuer.jwks(), "jwks");
  }

  /** The base version: its exact bytes and their JSON. */
  // the bytes are only read
  @SuppressWarnings("ArrayRecordComponent")
  private record Base(byte[] bytes, JsonObject json) {
    static Base of(byte[] bytes) {
      Validation<JsonValue> parsed = OffJson.parse(bytes);
      if (!parsed.isValid() || !(parsed.value() instanceof JsonObject json)) {
        throw new IllegalStateException("a stored version is not a JSON object");
      }
      return new Base(bytes, json);
    }

    String id() {
      return json.get("id").orElse(null) instanceof JsonString s ? s.value() : "";
    }

    /** The issuer's entry, exactly as stored; {@code null} if the base does not have it. */
    @Nullable JsonObject issuer(String issuer) {
      if (json.get("trustedIssuers").orElse(null) instanceof JsonArray array) {
        for (JsonValue entry : array.elements()) {
          if (entry instanceof JsonObject object
              && new JsonString(issuer).equals(object.get("issuer").orElse(null))) {
            return object;
          }
        }
      }
      return null;
    }
  }

  /** The keys, notes and issues of one issuer. */
  private static final class Work {
    final DraftRequest.Issuer issuer;
    final List<DraftIssue> issues = new ArrayList<>();
    final List<JsonValue> taken = new ArrayList<>();
    final List<String> kids = new ArrayList<>();
    final List<DraftNote> keyNotes = new ArrayList<>();
    DraftDirectory.@Nullable Listed listed;

    Work(DraftRequest.Issuer issuer) {
      this.issuer = issuer;
    }

    void issue(DraftIssue.Code code) {
      issues.add(DraftIssue.of(issuer.issuer(), code));
    }

    void unavailable(DraftIssue.Code code, FetchResult result) {
      switch (result) {
        case FetchResult.Fetched ok ->
            issues.add(new DraftIssue(issuer.issuer(), code, DraftCause.STATUS, ok.status(), null));
        case FetchResult.Failed failed -> {
          String cause = DraftCause.of(failed.failure());
          issues.add(
              new DraftIssue(
                  issuer.issuer(),
                  code,
                  cause,
                  cause.equals(DraftCause.STATUS) ? failed.status() : null,
                  null));
        }
      }
    }

    void directory(FetchResult result) {
      if (result instanceof FetchResult.Failed failed
          && failed.failure() == FetchFailure.TOO_LARGE) {
        issue(DraftIssue.Code.OFC_UNAVAILABLE);
        return;
      }
      if (!(result instanceof FetchResult.Fetched ok) || ok.status() != 200) {
        unavailable(DraftIssue.Code.OFC_UNAVAILABLE, result);
        return;
      }
      switch (DraftDirectory.read(ok.body(), issuer.issuer())) {
        case DraftDirectory.NotDirectory n -> issue(DraftIssue.Code.OFC_UNAVAILABLE);
        case DraftDirectory.NotListed n -> issue(DraftIssue.Code.NOT_IN_OFC_DIRECTORY);
        case DraftDirectory.Listed l -> listed = l;
      }
    }

    void keys(FetchResult result) {
      if (result instanceof FetchResult.Failed failed
          && failed.failure() == FetchFailure.TOO_LARGE) {
        issue(DraftIssue.Code.JWKS_TOO_LARGE);
        return;
      }
      if (!(result instanceof FetchResult.Fetched ok) || ok.status() != 200) {
        unavailable(DraftIssue.Code.JWKS_UNAVAILABLE, result);
        return;
      }
      switch (DraftJwks.read(ok.body())) {
        case DraftJwks.Invalid i -> issue(DraftIssue.Code.JWKS_INVALID);
        case DraftJwks.PrivateKey p -> issue(DraftIssue.Code.JWKS_PRIVATE_KEY);
        case DraftJwks.Keys k -> select(k.keys());
      }
    }

    private void select(List<DraftJwks.Key> keys) {
      List<DraftJwks.Key> usable = new ArrayList<>();
      for (DraftJwks.Key key : keys) {
        DraftNote.Code leftOut = key.leftOut();
        if (leftOut == null) {
          usable.add(key);
        } else {
          keyNotes.add(DraftNote.leftOut(issuer.issuer(), leftOut, key.kid(), key.position()));
        }
      }
      if (usable.isEmpty()) {
        issue(DraftIssue.Code.NO_USABLE_KEY);
        return;
      }
      List<String> listedKids = issuer.kids();
      Set<String> wanted = listedKids == null ? null : Set.copyOf(listedKids);
      if (listedKids != null) {
        Set<String> available = new LinkedHashSet<>();
        usable.forEach(k -> available.add(Objects.requireNonNull(k.kid())));
        for (String kid : listedKids) {
          if (!available.contains(kid)) {
            issues.add(DraftIssue.withKid(issuer.issuer(), DraftIssue.Code.KID_NOT_FOUND, kid));
          }
        }
      }
      for (DraftJwks.Key key : usable) {
        String kid = Objects.requireNonNull(key.kid());
        if (wanted == null || wanted.contains(kid)) {
          taken.add(Objects.requireNonNull(key.policyKey()));
          kids.add(kid);
        }
      }
    }

    void base(Base base) {
      JsonObject entry = base.issuer(issuer.issuer());
      if (entry == null || !(entry.get("keys").orElse(null) instanceof JsonArray keys)) {
        issue(DraftIssue.Code.NOT_IN_BASE);
        return;
      }
      for (JsonValue key : keys.elements()) {
        taken.add(key);
        if (key instanceof JsonObject k && k.get("id").orElse(null) instanceof JsonString id) {
          kids.add(id.value());
        }
      }
    }

    /** The notes of this issuer in their fixed order (AC-18). */
    List<DraftNote> notes(SupportedSet definitions) {
      List<DraftNote> notes = new ArrayList<>(keyNotes);
      // stable: keys of one code stay in JWKS order
      notes.sort(Comparator.comparing(DraftNote::code));
      DraftDirectory.Listed directory = listed;
      if (directory != null && !directory.kidsTruncated()) {
        for (String kid : kids) {
          if (!directory.kids().contains(kid)) {
            notes.add(DraftNote.notSeen(issuer.issuer(), kid));
          }
        }
      }
      for (ArtifactRef ref : issuer.allowedDefinitions()) {
        if (definitions.support(ref) == Support.UNSUPPORTED) {
          notes.add(DraftNote.notSupported(issuer.issuer(), ref));
        }
      }
      return notes;
    }
  }
}
