package org.openfitnessframework.off.evaluator.definition;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Violation;
import org.openfitnessframework.off.core.ViolationCode;
import org.openfitnessframework.off.core.definition.DefinitionPlugin;
import org.openfitnessframework.off.core.definition.ReportContext;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionDefinition;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.core.model.ExecutionStatus;
import org.openfitnessframework.off.core.value.TypedValue;

/**
 * The built-in plug-in for the specification's §7.3 example definition, attribute completeness
 * (Appendix A), at its exact digest (AC-5, AC-6). For a completed record with a {@code value}: both
 * {@code details.presentRecords} and {@code details.eligibleRecords} must be integer strings
 * ({@code 0}, or digits without a leading zero), else {@code INVALID_VALUE}; {@code
 * eligibleRecords} {@code "0"} gives {@code INCONCLUSIVE}; the value must equal {@code
 * presentRecords / eligibleRecords} truncated downward to 12 decimal places, else {@code
 * INVALID_VALUE}. Stateless and thread-safe.
 */
public final class AttributeCompletenessPlugin implements DefinitionPlugin {

  /** The definition's {@code id}. */
  public static final String ID = "https://defs.example.org/off/attribute-completeness/1.0";

  /** SHA-256 of the definition document of the specification. */
  public static final String SHA_256 =
      "9e2efca934af8ac63cd33de17381b3641b0ef24031fb6eeb06e216d3099e282d";

  /** The exact reference the plug-in checks. */
  public static final ArtifactRef DEFINITION =
      new ArtifactRef(ID, new Digest(Digest.SHA_256, SHA_256));

  /** Decimal places of the value (§7.3). */
  static final int SCALE = 12;

  private static final String PRESENT = "presentRecords";
  private static final String ELIGIBLE = "eligibleRecords";
  private static final Pattern INTEGER = Pattern.compile("0|[1-9][0-9]*");

  @Override
  public ArtifactRef definition() {
    return DEFINITION;
  }

  @Override
  public List<Violation> checkRecord(
      AssertionRecord record, AssertionDefinition definition, ReportContext context) {
    TypedValue value = record.value();
    if (record.executionStatus() != ExecutionStatus.COMPLETED || value == null) {
      return List.of();
    }
    JsonObject details = record.details();
    String present = count(details, PRESENT);
    if (present == null) {
      return List.of(invalid(details, PRESENT));
    }
    String eligible = count(details, ELIGIBLE);
    if (eligible == null) {
      return List.of(invalid(details, ELIGIBLE));
    }
    if (eligible.equals("0")) {
      return List.of(
          new Violation(
              ViolationCode.INCONCLUSIVE,
              "/details/" + ELIGIBLE,
              "no eligible record: the share cannot be computed"));
    }
    BigDecimal expected =
        new BigDecimal(present).divide(new BigDecimal(eligible), SCALE, RoundingMode.DOWN);
    BigDecimal actual;
    try {
      actual = new BigDecimal(value.value());
    } catch (NumberFormatException e) {
      return List.of(new Violation(ViolationCode.INVALID_VALUE, "/value", "not a decimal"));
    }
    if (actual.compareTo(expected) != 0) {
      return List.of(
          new Violation(
              ViolationCode.INVALID_VALUE,
              "/value",
              "the value is not presentRecords / eligibleRecords truncated to 12 decimal places"));
    }
    return List.of();
  }

  private static @Nullable String count(@Nullable JsonObject details, String name) {
    if (details == null) {
      return null;
    }
    Optional<JsonValue> member = details.get(name);
    if (member.isPresent()
        && member.get() instanceof JsonString text
        && INTEGER.matcher(text.value()).matches()) {
      return text.value();
    }
    return null;
  }

  private static Violation invalid(@Nullable JsonObject details, String name) {
    boolean exists = details != null && details.get(name).isPresent();
    return new Violation(
        ViolationCode.INVALID_VALUE,
        exists ? "/details/" + name : "",
        "details." + name + " must be an integer string");
  }
}
