package org.openfitnessframework.off.evaluator.conformance;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonLimits;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonPointer;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.EvaluationRequest;
import org.openfitnessframework.off.core.model.Evaluator;
import org.openfitnessframework.off.core.value.Timestamps;
import org.openfitnessframework.off.evaluator.definition.SupportedSet;
import org.openfitnessframework.off.evaluator.evaluate.DecisionIds;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationResult;
import org.openfitnessframework.off.evaluator.evaluate.OfflineEvaluation;
import org.openfitnessframework.off.evaluator.evaluate.PolicyFiles;

/**
 * {@code evaluate} (class core-evaluator, AC-17 to AC-20): PROJ-7's evaluation of the case's
 * request with the case's authorized policies and supported definitions, every indexed file as a
 * supplied file, the default total per evaluation, and a deterministic {@code decidedAt}, decision
 * {@code id} and {@code evaluator}.
 */
final class CaseEvaluation {

  /** The evaluator {@code id} of every decision the adapter writes (AC-19). */
  static final String EVALUATOR_ID = "https://open-fitness-framework.org/ova";

  /** {@code decidedAt} when the request bytes have no valid {@code evaluatedAt}. */
  static final Instant UNKNOWN_EVALUATED_AT = Instant.EPOCH;

  /** The service's default of {@code OVA_EVALUATION_MAX_TOTAL_BYTES}: 64 MiB. */
  static final long MAX_TOTAL_BYTES = 64L * 1024 * 1024;

  private CaseEvaluation() {}

  /** Evaluates the case and returns the {@code FitnessDecision} as JCS bytes. */
  static byte[] run(CaseDirectory caseDir) {
    ArtifactRef requestRef = caseDir.ref("request");
    byte[] request = caseDir.bytes(requestRef, CaseDirectory.pointer("request"));
    PolicyFiles policies = policies(caseDir, request);
    SupportedSet definitions = definitions(caseDir);
    List<byte[]> supplied = caseDir.suppliedFiles();

    Instant decidedAt = evaluatedAt(request);
    EvaluationResult result =
        OfflineEvaluation.service(
                policies,
                definitions,
                identity(),
                MAX_TOTAL_BYTES,
                // only for the resolution deadline: decidedAt is always given
                Clock.fixed(decidedAt, ZoneOffset.UTC),
                DecisionIds.fromRequestDigest())
            .evaluate(OfflineEvaluation.input(request, supplied, decidedAt, requestRef.id()));
    if (!(result instanceof EvaluationResult.Decided decided)) {
      // decidedAt is the request's own evaluatedAt or no evaluatedAt is readable
      throw new IllegalStateException("no decision: " + result.getClass().getSimpleName());
    }
    return Jcs.write(decided.decision()).value();
  }

  /** {@code evaluator}: the OVA's id and version (AC-19). */
  static Evaluator identity() {
    return new Evaluator(EVALUATOR_ID, AdapterInfo.VERSION);
  }

  /**
   * The authorized policies (AC-17, EC-6): {@code inputs.authorizedTrustPolicies}, each an input
   * that must be in the index; or else the request's {@code trustPolicy}, used with its bytes only
   * when the index holds them.
   */
  private static PolicyFiles policies(CaseDirectory caseDir, byte[] request) {
    List<ArtifactRef> listed = caseDir.refs("authorizedTrustPolicies");
    Set<ArtifactRef> authorized = new LinkedHashSet<>();
    Map<ArtifactRef, byte[]> bytes = new LinkedHashMap<>();
    if (listed != null) {
      for (int i = 0; i < listed.size(); i++) {
        ArtifactRef ref = listed.get(i);
        authorized.add(ref);
        bytes.put(
            ref,
            caseDir.bytes(
                ref, JsonPointer.append(CaseDirectory.pointer("authorizedTrustPolicies"), i)));
      }
    } else {
      ArtifactRef pinned = pinnedPolicy(request);
      if (pinned != null) {
        authorized.add(pinned);
        byte[] found = caseDir.bytesIfPresent(pinned);
        if (found != null) {
          bytes.put(pinned, found);
        }
      }
    }
    return new PolicyFiles(authorized, bytes);
  }

  /** The request's {@code trustPolicy}, if the bytes read as a valid request. */
  private static @Nullable ArtifactRef pinnedPolicy(byte[] request) {
    if (request.length > JsonLimits.DEFAULTS.maxDocumentBytes()) {
      return null;
    }
    Validation<EvaluationRequest> read = EvaluationRequest.read(request);
    return read.isValid() ? read.value().trustPolicy() : null;
  }

  /**
   * AC-17, EC-7: the listed definitions, each an input that must be in the index; "generic only"
   * except the §7.3 definition, which gets the built-in plug-in.
   */
  private static SupportedSet definitions(CaseDirectory caseDir) {
    List<ArtifactRef> listed = caseDir.refs("supportedDefinitions");
    if (listed == null) {
      return SupportedSet.empty();
    }
    List<byte[]> bytes = new ArrayList<>();
    for (int i = 0; i < listed.size(); i++) {
      bytes.add(
          caseDir.bytes(
              listed.get(i), JsonPointer.append(CaseDirectory.pointer("supportedDefinitions"), i)));
    }
    Validation<SupportedSet> set = SupportedSet.of(listed, bytes);
    if (!set.isValid()) {
      throw CaseException.of(
          CaseDirectory.pointer("supportedDefinitions") + " are not a valid supported set",
          set.violations());
    }
    return set.value();
  }

  /**
   * AC-19: the request's {@code evaluatedAt} when the bytes are a JSON object with a valid
   * timestamp there, otherwise {@link #UNKNOWN_EVALUATED_AT}.
   */
  static Instant evaluatedAt(byte[] request) {
    if (request.length > JsonLimits.DEFAULTS.maxDocumentBytes()) {
      return UNKNOWN_EVALUATED_AT;
    }
    Validation<JsonValue> json = OffJson.parse(request, JsonLimits.DEFAULTS);
    if (json.isValid() && json.value() instanceof JsonObject object) {
      JsonValue time = object.get("evaluatedAt").orElse(null);
      if (time != null) {
        Validation<Instant> instant = Timestamps.parse(time, "/evaluatedAt");
        if (instant.isValid()) {
          return instant.value();
        }
      }
    }
    return UNKNOWN_EVALUATED_AT;
  }
}
