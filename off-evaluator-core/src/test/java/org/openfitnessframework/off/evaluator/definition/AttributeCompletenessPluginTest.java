package org.openfitnessframework.off.evaluator.definition;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openfitnessframework.off.core.Violation;
import org.openfitnessframework.off.core.definition.ReportContext;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.AssertionDefinition;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.core.model.FitnessReportCredential;

class AttributeCompletenessPluginTest {

  private static final AttributeCompletenessPlugin PLUGIN = new AttributeCompletenessPlugin();

  private static byte[] resource(String name) throws IOException {
    try (InputStream in =
        AttributeCompletenessPluginTest.class.getResourceAsStream(
            "/spec-examples/appendix-a/" + name)) {
      return Objects.requireNonNull(in).readAllBytes();
    }
  }

  private static List<Violation> check(String status, String value, String details)
      throws IOException {
    String record =
        "{\"id\":\"h\",\"kind\":\"measurement\",\"definition\":{\"id\":\""
            + AttributeCompletenessPlugin.ID
            + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
            + AttributeCompletenessPlugin.SHA_256
            + "\"}},\"parameters\":{\"attribute\":\"height\"},\"executionStatus\":\""
            + status
            + "\""
            + (value.isEmpty()
                ? ""
                : ",\"value\":{\"type\":\"decimal\",\"value\":\""
                    + value
                    + "\",\"unit\":\"http://qudt.org/vocab/unit/UNITLESS\"}")
            + (details.isEmpty() ? "" : ",\"details\":" + details)
            + ",\"evidence\":[],\"limitations\":[]}";
    AssertionRecord parsed =
        AssertionRecord.read(OffJson.parse(record.getBytes(StandardCharsets.UTF_8)).value())
            .value();
    AssertionDefinition definition =
        AssertionDefinition.read(resource("definitions/attribute-completeness-1.0.json")).value();
    ReportContext context =
        ReportContext.of(
            FitnessReportCredential.read(resource("report.credential.json")).value().offReport());
    return PLUGIN.checkRecord(parsed, definition, context);
  }

  @Test
  void checksTheExactDefinition() throws IOException {
    assertThat(PLUGIN.definition()).isEqualTo(AttributeCompletenessPlugin.DEFINITION);
    assertThat(
            org.openfitnessframework.off.core.canon.Digests.sha256(
                    resource("definitions/attribute-completeness-1.0.json"))
                .value())
        .isEqualTo(AttributeCompletenessPlugin.SHA_256);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "0.987|{\"presentRecords\":\"987\",\"eligibleRecords\":\"1000\"}|",
        "0.333333333333|{\"presentRecords\":\"1\",\"eligibleRecords\":\"3\"}|",
        "0.3333333333330|{\"presentRecords\":\"1\",\"eligibleRecords\":\"3\"}|",
        "0.666666666666|{\"presentRecords\":\"2\",\"eligibleRecords\":\"3\"}|",
        "0.666666666667|{\"presentRecords\":\"2\",\"eligibleRecords\":\"3\"}|INVALID_VALUE /value",
        "0.98|{\"presentRecords\":\"987\",\"eligibleRecords\":\"1000\"}|INVALID_VALUE /value",
        "0|{\"presentRecords\":\"0\",\"eligibleRecords\":\"0\"}|INCONCLUSIVE /details/eligibleRecords",
        "1|{\"presentRecords\":\"01\",\"eligibleRecords\":\"1\"}|INVALID_VALUE /details/presentRecords",
        "1|{\"presentRecords\":\"1\",\"eligibleRecords\":\"1.0\"}|INVALID_VALUE /details/eligibleRecords",
        "1|{\"presentRecords\":\"1\",\"eligibleRecords\":1}|INVALID_VALUE /details/eligibleRecords",
        "1|{\"eligibleRecords\":\"1\"}|INVALID_VALUE ",
        "1|{\"presentRecords\":\"1\"}|INVALID_VALUE ",
        "1||INVALID_VALUE ",
      })
  void completedRecords(String value, String details, String expected) throws IOException {
    List<Violation> problems = check("completed", value, details == null ? "" : details);
    if (expected == null) {
      assertThat(problems).isEmpty();
    } else {
      assertThat(problems)
          .singleElement()
          .satisfies(v -> assertThat((v.code() + " " + v.pointer()).strip()).isEqualTo(expected));
    }
  }

  @Test
  void otherRecordsAreNotChecked() throws IOException {
    assertThat(check("error", "", "")).isEmpty();
    assertThat(check("inconclusive", "", "{\"presentRecords\":\"x\"}")).isEmpty();
  }
}
