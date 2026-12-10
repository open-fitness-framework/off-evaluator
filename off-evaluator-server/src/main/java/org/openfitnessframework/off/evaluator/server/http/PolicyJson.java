package org.openfitnessframework.off.evaluator.server.http;

import java.util.List;
import java.util.Locale;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.evaluator.policy.DiffValue;
import org.openfitnessframework.off.evaluator.policy.DraftNote;
import org.openfitnessframework.off.evaluator.policy.PolicyChange;
import org.openfitnessframework.off.evaluator.policy.PolicyDiff;
import org.openfitnessframework.off.evaluator.policy.PolicySummary;
import org.openfitnessframework.off.evaluator.policy.PolicyVersion;
import org.openfitnessframework.off.evaluator.policy.PolicyViolation;
import org.openfitnessframework.off.evaluator.policy.Retirement;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The JSON form of the store's results in the API, also used by the {@code ova policy} commands.
 */
public final class PolicyJson {

  private PolicyJson() {}

  /**
   * The digest in the specification's form.
   *
   * @param hex SHA-256, lower-case hex
   * @return {@code {"algorithm":"sha-256","value":hex}}
   */
  public static ObjectNode digest(String hex) {
    ObjectNode digest = Responses.JSON.createObjectNode();
    digest.put("algorithm", "sha-256");
    digest.put("value", hex);
    return digest;
  }

  /**
   * The metadata of a version (AC-16, AC-19); the {@code sub}s of the change records only for
   * policy administrators (AC-14).
   */
  static ObjectNode version(PolicyVersion version, boolean withSubs) {
    ObjectNode node = Responses.JSON.createObjectNode();
    node.put("id", version.policyId());
    node.put("version", version.version());
    node.set("digest", digest(version.digest()));
    node.put("size", version.size());
    node.put("kind", version.kind().code());
    node.put("addedAt", version.addedAt().toString());
    if (withSubs) {
      node.put("addedBy", version.addedBy());
    }
    Retirement retirement = version.retirement();
    node.put("retired", retirement != null);
    if (retirement != null) {
      node.put("retiredAt", retirement.at().toString());
      if (withSubs) {
        node.put("retiredBy", retirement.sub());
      }
    }
    return node;
  }

  /** An entry of the list of policies (AC-15). */
  static ObjectNode summary(PolicySummary summary) {
    ObjectNode node = Responses.JSON.createObjectNode();
    node.put("id", summary.policyId());
    PolicySummary.Newest newest = summary.newest();
    if (newest != null) {
      ObjectNode n = node.putObject("newest");
      n.put("version", newest.version());
      n.set("digest", digest(newest.digest()));
    }
    node.put("versionCount", summary.versionCount());
    return node;
  }

  /**
   * The violations of an invalid policy: pointer, code and, if known, the position (AC-26).
   *
   * @param violations the violations
   * @return the JSON array
   */
  public static ArrayNode violations(List<PolicyViolation> violations) {
    ArrayNode array = Responses.JSON.createArrayNode();
    for (PolicyViolation violation : violations) {
      ObjectNode node = array.addObject();
      node.put("pointer", violation.pointer());
      node.put("code", violation.code());
      PolicyViolation.Position position = violation.position();
      if (position != null) {
        ObjectNode p = node.putObject("position");
        p.put("byteOffset", position.byteOffset());
        p.put("line", position.line());
        p.put("column", position.column());
      }
    }
    return array;
  }

  /**
   * A diff as PROJ-4 defines it (AC-31).
   *
   * @param diff the diff
   * @return the JSON object
   */
  public static ObjectNode diff(PolicyDiff diff) {
    ObjectNode node = Responses.JSON.createObjectNode();
    ObjectNode from = node.putObject("from");
    from.put("id", diff.oldPolicyId());
    from.set("digest", digest(diff.oldDigest()));
    ObjectNode to = node.putObject("to");
    to.put("id", diff.newPolicyId());
    to.set("digest", digest(diff.newDigest()));
    node.put("samePolicy", diff.samePolicy());
    node.put("digestsEqual", diff.digestsEqual());
    node.put("noChangeInContent", diff.noChangeInContent());
    ArrayNode changes = node.putArray("changes");
    for (PolicyChange change : diff.changes()) {
      ObjectNode c = changes.addObject();
      c.put("kind", change.kind().name().toLowerCase(Locale.ROOT).replace('_', '-'));
      c.put("location", change.location());
      DiffValue oldValue = change.oldValue();
      if (oldValue != null) {
        c.set("oldValue", value(oldValue));
      }
      DiffValue newValue = change.newValue();
      if (newValue != null) {
        c.set("newValue", value(newValue));
      }
    }
    return node;
  }

  /**
   * The notes of a draft (PROJ-8, AC-17), or of a checked policy file (PROJ-15, AC-5).
   *
   * @param notes the notes
   * @return the JSON array
   */
  public static ArrayNode notes(List<DraftNote> notes) {
    ArrayNode array = Responses.JSON.createArrayNode();
    for (DraftNote note : notes) {
      ObjectNode n = array.addObject();
      String issuer = note.issuer();
      if (issuer != null) {
        n.put("issuer", issuer);
      }
      n.put("code", note.code().name());
      String kid = note.kid();
      if (kid != null) {
        n.put("kid", kid);
      }
      Integer position = note.position();
      if (position != null) {
        n.put("position", position.intValue());
      }
      ArtifactRef definition = note.definition();
      if (definition != null) {
        ObjectNode d = n.putObject("definition");
        d.put("id", definition.id());
        ObjectNode digest = d.putObject("digest");
        digest.put("algorithm", definition.digest().algorithm());
        digest.put("value", definition.digest().value());
      }
    }
    return array;
  }

  private static ObjectNode value(DiffValue value) {
    ObjectNode node = Responses.JSON.createObjectNode();
    node.put("source", value.source().name().toLowerCase(Locale.ROOT).replace('_', '-'));
    JsonValue json = value.value();
    if (json != null) {
      Validation<byte[]> bytes = Jcs.write(json);
      if (!bytes.isValid()) {
        throw new IllegalStateException("a diff value cannot be written as JSON");
      }
      node.set("value", Responses.JSON.readTree(bytes.value()));
    }
    return node;
  }
}
