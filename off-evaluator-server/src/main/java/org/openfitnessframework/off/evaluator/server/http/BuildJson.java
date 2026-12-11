package org.openfitnessframework.off.evaluator.server.http;

import java.util.List;
import org.openfitnessframework.off.core.value.Timestamps;
import org.openfitnessframework.off.evaluator.build.BuildViolation;
import org.openfitnessframework.off.evaluator.build.DiscoveryRecord;
import org.openfitnessframework.off.evaluator.build.OfcDiscovery;
import org.openfitnessframework.off.evaluator.build.OpenTrustRecord;
import org.openfitnessframework.off.evaluator.policy.OpenTrust;
import org.openfitnessframework.off.evaluator.resolve.Answer;
import org.openfitnessframework.off.evaluator.resolve.AskedSource;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** The JSON members of build answers and problems (PROJ-11, PROJ-12). */
public final class BuildJson {

  private BuildJson() {}

  /**
   * {@code record.discovery} (AC-24).
   *
   * @param discovery what the search found
   * @return the member
   */
  public static ObjectNode discovery(DiscoveryRecord discovery) {
    ObjectNode node = Responses.JSON.createObjectNode();
    ObjectNode profile = node.putObject("profile");
    String purpose = discovery.purpose();
    if (purpose == null) {
      profile.put("by", "pinned");
    } else {
      profile.put("by", "purpose");
      profile.put("purpose", purpose);
    }
    ObjectNode reports = node.putObject("reports");
    reports.put("assetId", discovery.assetId());
    reports.put("withdrawn", "include");
    reports.put("searchedAt", Timestamps.format(discovery.searchedAt()));
    reports.put("pages", discovery.pages());
    reports.put("listed", discovery.listed());
    reports.put("pinned", discovery.pinned());
    reports.put("notYetValid", discovery.notYetValid());
    reports.put("withdrawnPinned", discovery.withdrawnPinned());
    reports.put("stopped", discovery.stopped());
    return node;
  }

  /**
   * {@code record.openTrust} (PROJ-12, AC-16).
   *
   * @param record the generated policy's record
   * @return the member
   */
  public static ObjectNode openTrust(OpenTrustRecord record) {
    ObjectNode node = Responses.JSON.createObjectNode();
    node.put("policy", record.policy().apiName());
    node.set("issuers", issuers(record.issuers()));
    ArrayNode notes = node.putArray("notes");
    for (OpenTrust.Note note : record.notes()) {
      ObjectNode entry = notes.addObject();
      entry.put("issuer", note.issuer());
      entry.put("code", note.code().name());
      String kid = note.kid();
      Integer position = note.position();
      if (kid != null) {
        entry.put("kid", kid);
      } else if (position != null) {
        entry.put("position", position.intValue());
      }
    }
    return node;
  }

  /**
   * The issuers of {@code record.openTrust} and of {@code OPEN_TRUST_NO_ISSUER} (PROJ-12, AC-8,
   * AC-16).
   *
   * @param issuers every issuer considered, sorted by URI
   * @return {@code [{"issuer": …, "trusted": …, "keys" | "code" [, "cause"]}, …]}
   */
  public static ArrayNode issuers(List<OpenTrust.IssuerOutcome> issuers) {
    ArrayNode list = Responses.JSON.createArrayNode();
    for (OpenTrust.IssuerOutcome outcome : issuers) {
      ObjectNode entry = list.addObject();
      entry.put("issuer", outcome.issuer());
      entry.put("trusted", outcome.trusted());
      Integer keys = outcome.keys();
      OpenTrust.Code code = outcome.code();
      if (keys != null) {
        entry.put("keys", keys.intValue());
      }
      if (code != null) {
        entry.put("code", code.name());
      }
      String cause = outcome.cause();
      if (cause != null) {
        entry.put("cause", cause);
      }
    }
    return list;
  }

  /**
   * {@code violations} of {@code BUILD_INVALID} (AC-3, AC-12).
   *
   * @param violations the issues
   * @return {@code [{"pointer": …, "code": …}, …]}
   */
  public static ArrayNode violations(List<BuildViolation> violations) {
    ArrayNode list = Responses.JSON.createArrayNode();
    for (BuildViolation v : violations) {
      ObjectNode entry = list.addObject();
      entry.put("pointer", v.pointer());
      entry.put("code", v.code());
    }
    return list;
  }

  /**
   * {@code sources} of {@code PROFILE_NOT_FOUND} (AC-10): each source asked and its answer, as in
   * the resolution record.
   *
   * @param asked the sources
   * @return the list
   */
  public static ArrayNode sources(List<AskedSource> asked) {
    ArrayNode list = Responses.JSON.createArrayNode();
    for (AskedSource source : asked) {
      list.add(EvaluationJson.asked(source));
    }
    return list;
  }

  /**
   * The sources and answers for the problem's {@code detail} (AC-10, EC-6).
   *
   * @param asked the sources
   * @return {@code ""} without sources, else e.g. {@code " Sources asked: ofc: deleted; …."}
   */
  public static String sourcesText(List<AskedSource> asked) {
    if (asked.isEmpty()) {
      return "";
    }
    StringBuilder text = new StringBuilder(" Sources asked: ");
    for (int i = 0; i < asked.size(); i++) {
      AskedSource source = asked.get(i);
      if (i > 0) {
        text.append("; ");
      }
      text.append(source.source()).append(": ").append(source.answer().name());
      if (source.answer() instanceof Answer.Unavailable unavailable) {
        text.append(" (").append(unavailable.cause()).append(')');
      }
    }
    return text.append('.').toString();
  }

  /**
   * {@code versions} of {@code PROFILE_AMBIGUOUS} (AC-11).
   *
   * @param versions the listed profiles, already sorted
   * @return the list
   */
  public static ArrayNode versions(List<OfcDiscovery.ListedProfile> versions) {
    ArrayNode list = Responses.JSON.createArrayNode();
    for (OfcDiscovery.ListedProfile profile : versions) {
      ObjectNode entry = list.addObject();
      entry.put("id", profile.id());
      entry.put("version", profile.version());
      entry.set("digest", EvaluationJson.digest(profile.digest()));
    }
    return list;
  }
}
