package org.openfitnessframework.off.evaluator.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.evaluator.e2e.DecisionComparison.Limitations;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * PROJ-14, AC-17: the comparison reports each difference with its JSON Pointer and accepts the
 * differences AC-10, AC-11 and AC-13 allow. Runs in every build; needs no OVA.
 */
class DecisionComparisonTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String REQUEST_ID = "https://city.example/evaluations/e-1";
  private static final String ASSET = "https://city.example/assets/a";

  /** A small decision in the shape of the specification's expected decisions. */
  private static ObjectNode expected() {
    return (ObjectNode)
        JSON.readTree(
            """
            {
              "specVersion": "0.3-draft",
              "type": "FitnessDecision",
              "id": "https://city.example/decisions/e-1",
              "request": {
                "id": "https://city.example/evaluations/e-1.json",
                "digest": {"algorithm": "sha-256", "value": "aa"}
              },
              "evaluator": {"id": "https://city.example/agent", "version": "1.4.0"},
              "decidedAt": "2026-11-28T12:00:05Z",
              "evaluationStatus": "completed",
              "result": "NOT_FIT",
              "requirementResults": [
                {
                  "id": "schema",
                  "outcome": "PASS",
                  "reasons": ["PREDICATE_SATISFIED"],
                  "acceptedTrace": [
                    {"report": "https://v.example/r1", "assertion": "schema", "predicate": "PASS"}
                  ],
                  "excludedTrace": []
                },
                {
                  "id": "complete",
                  "outcome": "FAIL",
                  "reasons": ["PREDICATE_NOT_SATISFIED"],
                  "acceptedTrace": [
                    {"report": "https://v.example/r1", "assertion": "c", "predicate": "FAIL"},
                    {"report": "https://v.example/r2", "assertion": "c", "predicate": "PASS"}
                  ],
                  "excludedTrace": []
                }
              ],
              "errors": [],
              "limitations": [
                "Evidence set: as submitted; no discovery was performed.",
                "Revocation: not checked."
              ]
            }
            """);
  }

  /** What the OVA answers for {@link #expected()}: other id and evaluator, own request id. */
  private static ObjectNode actual() {
    ObjectNode actual = expected().deepCopy();
    actual.put("id", "urn:uuid:0f8fad5b-d9cb-469f-a165-70867728950e");
    ((ObjectNode) actual.path("evaluator")).put("id", "https://open-fitness-framework.org/ova");
    ((ObjectNode) actual.path("request")).put("id", REQUEST_ID);
    return actual;
  }

  @Test
  void aSuppliedDecisionThatReproducesTheExampleHasNoDifference() {
    assertThat(DecisionComparison.supplied(expected(), actual(), REQUEST_ID, Limitations.EQUAL))
        .isEmpty();
  }

  @Test
  void aSingleTraceEntryIsReportedWithItsPointer() {
    ObjectNode actual = actual();
    ((ObjectNode) actual.at("/requirementResults/1/acceptedTrace/1")).put("predicate", "FAIL");

    assertThat(DecisionComparison.supplied(expected(), actual, REQUEST_ID, Limitations.EQUAL))
        .containsExactly("/requirementResults/1/acceptedTrace/1/predicate");
  }

  @Test
  void aMissingOrExtraTraceEntryIsReportedWithItsIndex() {
    ObjectNode actual = actual();
    ((ArrayNode) actual.at("/requirementResults/1/acceptedTrace")).remove(1);
    ((ArrayNode) actual.at("/requirementResults/0/excludedTrace"))
        .addObject()
        .put("report", "https://v.example/r3");

    assertThat(DecisionComparison.supplied(expected(), actual, REQUEST_ID, Limitations.EQUAL))
        .containsExactly(
            "/requirementResults/0/excludedTrace/0", "/requirementResults/1/acceptedTrace/1");
  }

  @Test
  void anExtraLimitationsLineIsReportedForAppendixAAndAGuide() {
    ObjectNode actual = actual();
    ((ArrayNode) actual.path("limitations")).add("Something else.");

    assertThat(DecisionComparison.supplied(expected(), actual, REQUEST_ID, Limitations.EQUAL))
        .containsExactly("/limitations/2");
    assertThat(DecisionComparison.supplied(expected(), actual, REQUEST_ID, Limitations.AFTER_FIRST))
        .containsExactly("/limitations/2");
  }

  @Test
  void anErrorsCodeIsReportedWithItsPointer() {
    ObjectNode expected = expected();
    expected.put("evaluationStatus", "error");
    expected.putNull("result");
    ((ArrayNode) expected.path("errors"))
        .addObject()
        .put("code", "UNSUPPORTED_EXTENSION")
        .put("message", "m");
    ObjectNode actual = expected.deepCopy();
    actual.put("id", "urn:uuid:x");
    ((ObjectNode) actual.path("request")).put("id", REQUEST_ID);
    ((ObjectNode) actual.at("/errors/0")).put("code", "INVALID_REQUEST");

    assertThat(DecisionComparison.supplied(expected, actual, REQUEST_ID, Limitations.EQUAL))
        .containsExactly("/errors/0/code");
  }

  @Test
  void everyDifferenceIsListedNotOnlyTheFirst() {
    ObjectNode actual = actual();
    actual.put("result", "FIT");
    actual.put("decidedAt", "2026-11-28T12:00:06Z");
    actual.remove("errors");
    actual.put("extra", 1);

    assertThat(DecisionComparison.supplied(expected(), actual, REQUEST_ID, Limitations.EQUAL))
        .containsExactly("/decidedAt", "/errors", "/extra", "/result");
  }

  @Test
  void ac10RequestIdMustBeThePostedRequestsOwnIdAndTheDigestMustBeEqual() {
    ObjectNode actual = actual();
    ((ObjectNode) actual.at("/request/digest")).put("value", "bb");

    assertThat(
            DecisionComparison.supplied(
                expected(), actual, REQUEST_ID + "-other", Limitations.EQUAL))
        .containsExactly("/request/digest/value", "/request/id");
  }

  @Test
  void ac11AGuideMayWordItsFirstLineDifferentlyAppendixAMayNot() {
    ObjectNode actual = actual();
    ((ArrayNode) actual.path("limitations"))
        .set(0, "Evidence set: as submitted; no discovery was performed by the evaluator.");

    assertThat(DecisionComparison.supplied(expected(), actual, REQUEST_ID, Limitations.AFTER_FIRST))
        .isEmpty();
    assertThat(DecisionComparison.supplied(expected(), actual, REQUEST_ID, Limitations.EQUAL))
        .containsExactly("/limitations/0");

    ((ArrayNode) actual.path("limitations")).set(1, "Revocation: checked.");
    assertThat(DecisionComparison.supplied(expected(), actual, REQUEST_ID, Limitations.AFTER_FIRST))
        .containsExactly("/limitations/1");
  }

  @Test
  void ac13ABuiltDecisionMayDifferInRequestAndHasTheDiscoveryLineFirst() {
    ObjectNode actual = actual();
    ((ObjectNode) actual.path("request"))
        .put("id", "https://ofc.example/evaluations/built")
        .putObject("digest")
        .put("algorithm", "sha-256")
        .put("value", "cc");
    ((ArrayNode) actual.path("limitations"))
        .set(
            0,
            DecisionComparison.DISCOVERY_START
                + ASSET
                + " at 2026-11-28T12:00:05Z"
                + DecisionComparison.DISCOVERY_END);

    assertThat(DecisionComparison.built(expected(), actual, ASSET)).isEmpty();

    ((ArrayNode) actual.path("limitations")).set(0, "Evidence set: as submitted.");
    assertThat(DecisionComparison.built(expected(), actual, ASSET))
        .containsExactly("/limitations/0");
    ((ArrayNode) actual.path("limitations"))
        .set(
            0,
            DecisionComparison.DISCOVERY_START
                + "https://other.example/asset at 2026-11-28T12:00:05Z"
                + DecisionComparison.DISCOVERY_END);
    assertThat(DecisionComparison.built(expected(), actual, ASSET))
        .containsExactly("/limitations/0");
  }

  @Test
  void numbersAreComparedByValueAndPointersAreEscaped() {
    JsonNode one = JSON.readTree("{\"a/b\": 1.0, \"c~d\": [1, 2]}");
    JsonNode other = JSON.readTree("{\"a/b\": 1, \"c~d\": [1, 3]}");

    assertThat(DecisionComparison.differences(one, other)).containsExactly("/c~0d/1");
    assertThat(DecisionComparison.differences(one, JSON.readTree("{\"a/b\": 2}")))
        .containsExactly("/a~1b", "/c~0d");
    assertThat(DecisionComparison.differences(JSON.readTree("[1]"), JSON.readTree("{}")))
        .containsExactly("");
    assertThat(DecisionComparison.describe(java.util.List.of("", "/a"))).isEqualTo("`/`, `/a`");
  }

  @Test
  void aMissingLimitationsMemberIsADifference() {
    ObjectNode actual = actual();
    actual.remove("limitations");

    assertThat(DecisionComparison.supplied(expected(), actual, REQUEST_ID, Limitations.AFTER_FIRST))
        .containsExactly("/limitations");
    assertThat(DecisionComparison.supplied(expected(), actual, REQUEST_ID, Limitations.EQUAL))
        .containsExactly("/limitations");
  }
}
