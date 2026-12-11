package org.openfitnessframework.off.evaluator.server.http;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.evaluator.build.DiscoveryRecord;
import org.openfitnessframework.off.evaluator.build.OpenTrustRecord;
import org.openfitnessframework.off.evaluator.definition.SupportedSet;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationRecord;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationResult;
import org.openfitnessframework.off.evaluator.policy.PolicyKind;
import org.openfitnessframework.off.evaluator.resolve.Answer;
import org.openfitnessframework.off.evaluator.resolve.AskedSource;
import org.openfitnessframework.off.evaluator.resolve.Outcome;
import org.openfitnessframework.off.evaluator.resolve.RecordEntry;
import org.openfitnessframework.off.evaluator.resolve.ResolutionRecord;
import org.openfitnessframework.off.evaluator.resolve.UnusedFile;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** The JSON form of evaluation answers and the definitions listing (AC-8, AC-26 to AC-36). */
public final class EvaluationJson {

  private EvaluationJson() {}

  /** {@code {"definitions": [...]}} (AC-8). */
  static ObjectNode supported(SupportedSet set) {
    ObjectNode body = Responses.JSON.createObjectNode();
    ArrayNode list = body.putArray("definitions");
    for (SupportedSet.Listed listed : set.listed()) {
      ObjectNode entry = ref(listed.ref());
      entry.put("support", listed.support().apiName());
      list.add(entry);
    }
    return body;
  }

  /**
   * {@code {"decision": …, "request": …, "record": …}}: the decision's JCS bytes, the request's
   * original bytes when they are strict JSON (else {@code null}), and the record.
   *
   * @param decided the evaluation's end
   * @return the JSON bytes
   */
  public static byte[] answer(EvaluationResult.Decided decided) {
    return answer(decided, null);
  }

  /**
   * The answer of a build (PROJ-11, AC-22 to AC-24): as {@link #answer(EvaluationResult.Decided)},
   * with {@code discovery} in the record.
   *
   * @param decided the evaluation's end
   * @param discovery what the search found; {@code null} for a supplied request
   * @return the JSON bytes
   */
  public static byte[] answer(
      EvaluationResult.Decided decided, @Nullable DiscoveryRecord discovery) {
    return answer(decided, discovery, null);
  }

  /**
   * The answer of an open-trust build (PROJ-12, AC-16): as {@link #answer(EvaluationResult.Decided,
   * DiscoveryRecord)}, with {@code openTrust} in the record.
   *
   * @param decided the evaluation's end
   * @param discovery what the search found; {@code null} for a supplied request
   * @param openTrust the generated policy's record; {@code null} for a curated build
   * @return the JSON bytes
   */
  public static byte[] answer(
      EvaluationResult.Decided decided,
      @Nullable DiscoveryRecord discovery,
      @Nullable OpenTrustRecord openTrust) {
    byte[] decision = Jcs.write(decided.decision()).value();
    byte[] request = decided.requestJson();
    ObjectNode recordNode = record(decided.record());
    if (discovery != null) {
      recordNode.set("discovery", BuildJson.discovery(discovery));
    }
    if (openTrust != null) {
      recordNode.set("openTrust", BuildJson.openTrust(openTrust));
    }
    byte[] record = Responses.JSON.writeValueAsBytes(recordNode);
    ByteArrayOutputStream out =
        new ByteArrayOutputStream(
            decision.length + (request == null ? 4 : request.length) + record.length + 40);
    out.writeBytes(ascii("{\"decision\":"));
    out.writeBytes(decision);
    out.writeBytes(ascii(",\"request\":"));
    out.writeBytes(request == null ? ascii("null") : request);
    out.writeBytes(ascii(",\"record\":"));
    out.writeBytes(record);
    out.writeBytes(ascii("}"));
    return out.toByteArray();
  }

  static ObjectNode record(EvaluationRecord record) {
    ObjectNode node = Responses.JSON.createObjectNode();
    ArrayNode reports = node.putArray("reports");
    for (EvaluationRecord.ReportEntry entry : record.reports()) {
      ObjectNode report = ref(entry.ref());
      report.put("status", entry.status().apiName());
      if (entry.status() == EvaluationRecord.ReportStatus.EXCLUDED) {
        ArrayNode reasons = report.putArray("reasons");
        entry.reasons().forEach(reasons::add);
      }
      ArtifactRef primary = entry.duplicateOf();
      if (primary != null) {
        report.set("duplicateOf", ref(primary));
      }
      reports.add(report);
    }
    EvaluationRecord.PolicyEntry policy = record.trustPolicy();
    if (policy == null) {
      node.putNull("trustPolicy");
    } else {
      ObjectNode trustPolicy = ref(policy.ref());
      trustPolicy.put("state", policy.state().apiName());
      PolicyKind kind = policy.kind();
      if (kind != null) {
        // PROJ-12, AC-15
        trustPolicy.put("kind", kind.code());
      }
      node.set("trustPolicy", trustPolicy);
    }
    ArrayNode definitions = node.putArray("definitions");
    for (EvaluationRecord.DefinitionUse use : record.definitions()) {
      ObjectNode definition = ref(use.ref());
      definition.put("support", use.support().apiName());
      definitions.add(definition);
    }
    ResolutionRecord resolution = record.resolution();
    if (resolution == null) {
      node.putNull("resolution");
    } else {
      node.set("resolution", resolution(resolution));
    }
    return node;
  }

  static ObjectNode resolution(ResolutionRecord resolution) {
    ObjectNode node = Responses.JSON.createObjectNode();
    ArrayNode artifacts = node.putArray("artifacts");
    for (RecordEntry entry : resolution.entries()) {
      ObjectNode artifact = Responses.JSON.createObjectNode();
      artifact.put("role", entry.role().specName());
      artifact.put("id", entry.ref().id());
      artifact.set("digest", digest(entry.ref().digest()));
      ArrayNode asked = artifact.putArray("asked");
      for (AskedSource source : entry.asked()) {
        asked.add(asked(source));
      }
      switch (entry.outcome()) {
        case Outcome.Resolved resolved -> {
          artifact.put("outcome", "resolved");
          artifact.put("source", resolved.source());
          artifact.put("fromCache", resolved.fromCache());
        }
        case Outcome.Missing missing -> artifact.put("outcome", "missing");
      }
      artifacts.add(artifact);
    }
    ArrayNode unused = node.putArray("unusedFiles");
    List<UnusedFile> files =
        resolution.unusedFiles().stream()
            .sorted(Comparator.comparing((UnusedFile f) -> f.digest().value()))
            .toList();
    for (UnusedFile file : files) {
      ObjectNode entry = Responses.JSON.createObjectNode();
      entry.set("digest", digest(file.digest()));
      entry.put("size", file.size());
      unused.add(entry);
    }
    return node;
  }

  static ObjectNode asked(AskedSource source) {
    ObjectNode node = Responses.JSON.createObjectNode();
    node.put("source", source.source());
    Answer answer = source.answer();
    node.put("answer", answer.name());
    switch (answer) {
      case Answer.Deleted deleted -> {
        String at = deleted.deletedAt();
        String reason = deleted.reason();
        if (at != null && reason != null) {
          node.put("deletedAt", at);
          node.put("reason", reason);
        }
      }
      case Answer.Unavailable unavailable -> {
        String cause = unavailable.cause();
        if (cause.startsWith("status ")) {
          node.put("cause", "status");
          node.put("status", Integer.parseInt(cause.substring("status ".length())));
        } else {
          node.put("cause", cause);
        }
      }
      case Answer.NotFound n -> {
        // no details
      }
      case Answer.OtherBytes o -> {
        // no details
      }
      case Answer.TooLarge t -> {
        // no details
      }
    }
    return node;
  }

  static ObjectNode ref(ArtifactRef ref) {
    ObjectNode node = Responses.JSON.createObjectNode();
    node.put("id", ref.id());
    node.set("digest", digest(ref.digest()));
    return node;
  }

  static ObjectNode digest(Digest digest) {
    ObjectNode node = Responses.JSON.createObjectNode();
    node.put("algorithm", digest.algorithm());
    node.put("value", digest.value());
    return node;
  }

  private static byte[] ascii(String text) {
    return text.getBytes(StandardCharsets.US_ASCII);
  }
}
