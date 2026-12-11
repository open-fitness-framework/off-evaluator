package org.openfitnessframework.off.evaluator.observe;

/**
 * What the core reports for the metrics (PROJ-13, AC-18). Every argument comes from a fixed set
 * named here or by the caller's constants; never an organisation, {@code sub}, id, digest, URL or
 * host (AC-19). The server implements it with Prometheus; {@link #NONE} ignores everything. An
 * implementation must be thread-safe and must not throw.
 */
public interface CoreMetrics {

  /** Ignores everything: for the command line, the conformance adapter and tests. */
  CoreMetrics NONE = new CoreMetrics() {};

  /** Source of a supplied file. */
  String SUPPLIED = "supplied";

  /** Source of the policy store. */
  String STORE = "store";

  /** Source of the artifact cache. */
  String CACHE = "cache";

  /** Source of the OFC. */
  String OFC = "ofc";

  /** Source of any mirror. */
  String MIRROR = "mirror";

  /** Source of an {@code id} location. */
  String ID = "id";

  /** Admission of an evaluation without waiting. */
  String IMMEDIATE = "immediate";

  /** Admission of an evaluation after waiting in the byte budget. */
  String WAITED = "waited";

  /** An evaluation the byte budget refused. */
  String REFUSED = "refused";

  /**
   * One source answered for one artifact.
   *
   * @param source {@link #SUPPLIED}, {@link #STORE}, {@link #CACHE}, {@link #OFC}, {@link #MIRROR}
   *     or {@link #ID}
   * @param result {@code resolved} or the answer's name in the resolution record ({@code
   *     not-found}, {@code deleted}, {@code other-bytes}, {@code too-large}, {@code unavailable})
   */
  default void artifactResolution(String source, String result) {}

  /**
   * One network fetch of an artifact ended.
   *
   * @param source {@link #OFC}, {@link #MIRROR} or {@link #ID}
   * @param nanos how long it took
   */
  default void artifactFetch(String source, long nanos) {}

  /**
   * One fetch of a policy draft ended.
   *
   * @param source {@code jwks} or {@code ofc-directory}
   * @param result {@code fetched}, {@code status}, {@code too-large}, {@code timeout}, {@code
   *     connection} or {@code refused}
   */
  default void draftFetch(String source, String result) {}

  /**
   * The byte budget's verdict on one evaluation, reported when its lease closes.
   *
   * @param result {@link #IMMEDIATE}, {@link #WAITED} or {@link #REFUSED}
   */
  default void admission(String result) {}

  /**
   * One query of the policy store ended (successfully or not).
   *
   * @param name the query's fixed name
   * @param nanos how long it took
   */
  default void query(String name, long nanos) {}

  /**
   * One page of a search at the OFC asked by a build (PROJ-11, AC-34).
   *
   * @param target {@code profiles} or {@code reports}
   * @param result {@code ok}, {@code unavailable} or {@code invalid}
   */
  default void discoverySearch(String target, String result) {}

  /**
   * One open-trust build generated a policy or was refused (PROJ-12, AC-22).
   *
   * @param policy {@code stored}, {@code reused}, {@code refused} or, on the command line, {@code
   *     generated}
   * @param trusted the number of issuers trusted
   * @param leftOut the number of issuers left out
   */
  default void openTrust(String policy, int trusted, int leftOut) {}
}
