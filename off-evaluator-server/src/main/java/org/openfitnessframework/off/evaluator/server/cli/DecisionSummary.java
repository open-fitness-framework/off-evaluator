package org.openfitnessframework.off.evaluator.server.cli;

import java.util.List;
import org.openfitnessframework.off.core.model.DecisionError;
import org.openfitnessframework.off.core.model.DecisionResult;
import org.openfitnessframework.off.core.model.FitnessDecision;
import org.openfitnessframework.off.core.model.RequirementResult;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationRecord;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationRecord.ReportEntry;

/**
 * The human-readable summary of a decision (PROJ-9, AC-9): plain text, no colour or symbol needed
 * to understand it. Holds only what the decision and the record say: ids, codes and outcomes.
 */
final class DecisionSummary {

  private static final String INDENT = "  ";

  private DecisionSummary() {}

  static String of(FitnessDecision decision, EvaluationRecord record) {
    StringBuilder out = new StringBuilder();
    DecisionResult result = decision.result();
    if (result == null) {
      out.append("Result: evaluation error (")
          .append(String.join(", ", decision.errors().stream().map(DecisionError::code).toList()))
          .append(")\n");
    } else {
      out.append("Result: ").append(result.specName()).append('\n');
    }
    out.append("Decision: ").append(decision.id()).append('\n');
    out.append("Decided at: ")
        .append(org.openfitnessframework.off.core.value.Timestamps.format(decision.decidedAt()))
        .append('\n');
    out.append("Request: ").append(decision.request().id()).append('\n');

    out.append("Requirements:");
    if (decision.requirementResults().isEmpty()) {
      out.append(" none\n");
    } else {
      out.append('\n');
      for (RequirementResult requirement : decision.requirementResults()) {
        out.append(INDENT)
            .append(requirement.id())
            .append(": ")
            .append(requirement.outcome().specName())
            .append(reasons(requirement.reasons()))
            .append('\n');
      }
    }

    out.append("Reports:");
    if (record.reports().isEmpty()) {
      out.append(" none\n");
    } else {
      out.append('\n');
      for (ReportEntry report : record.reports()) {
        out.append(INDENT).append(report.ref().id()).append(": ").append(report.status().apiName());
        if (report.status() == EvaluationRecord.ReportStatus.EXCLUDED) {
          out.append(reasons(report.reasons()));
        }
        if (report.duplicateOf() != null) {
          out.append(" (duplicate of ").append(report.duplicateOf().id()).append(')');
        }
        out.append('\n');
      }
    }

    out.append("Limitations:");
    if (decision.limitations().isEmpty()) {
      out.append(" none\n");
    } else {
      out.append('\n');
      for (String limitation : decision.limitations()) {
        out.append(INDENT).append(limitation).append('\n');
      }
    }
    return out.toString();
  }

  private static String reasons(List<String> reasons) {
    return reasons.isEmpty() ? "" : " (" + String.join(", ", reasons) + ")";
  }
}
