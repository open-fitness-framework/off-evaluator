package org.openfitnessframework.off.evaluator.server.cli;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.evaluator.definition.SupportedSet;
import org.openfitnessframework.off.evaluator.policy.PolicyCheck;
import org.openfitnessframework.off.evaluator.policy.StoreInput;
import org.openfitnessframework.off.evaluator.server.config.EvaluationConfiguration;
import org.openfitnessframework.off.evaluator.server.http.PolicyJson;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code ova policy validate} (PROJ-15, AC-3 to AC-7): checks policy files by the rules adding a
 * version applies, without the store's own rules; offline, without a database or network.
 */
@Command(
    name = "validate",
    mixinStandardHelpOptions = true,
    sortOptions = false,
    usageHelpAutoWidth = true,
    description = {
      "Check trust policy files offline by the rules the OVA applies when a version is added.",
      "Settings from the environment: OVA_DEFINITIONS_DIR (when --definitions is not given).",
      "With --json: one array, one object per file in argument order with the members file, valid,"
          + " id, version, digest, violations (pointer, code, position) and notes."
    },
    exitCodeListHeading = "%nExit codes:%n",
    exitCodeList = {
      "0:Every file is a valid trust policy (notes do not make a file invalid).",
      "1:At least one file is not a valid trust policy.",
      "2:Invalid usage (no file, a missing or unreadable file, a bad definitions folder)."
    },
    footerHeading = "%nExample:%n",
    footer = {"  ova policy validate --definitions definitions/ policies/main.json"})
final class PolicyValidateCommand extends PolicySubcommand {

  /** The violation code of a file larger than 16 MiB, as the API's problem for it. */
  static final String TOO_LARGE = "POLICY_TOO_LARGE";

  @Parameters(
      arity = "1..*",
      paramLabel = "<file>",
      description = "Check this trust policy file (repeat for more).")
  List<Path> files = new ArrayList<>();

  @Option(
      names = "--definitions",
      paramLabel = "<dir>",
      description =
          "Note allowed definitions this folder does not hold (else OVA_DEFINITIONS_DIR).")
  @Nullable String definitions;

  @Option(names = "--json", description = "Print one JSON array with one object per file.")
  boolean json;

  PolicyValidateCommand(Map<String, String> environment, OutputStream stdout) {
    super(environment, stdout);
  }

  @Override
  String name() {
    return "ova policy validate";
  }

  @Override
  int execute() throws IOException {
    SupportedSet supported = definitions(definitions, environment);
    for (Path file : files) {
      readable(file, file.toString());
    }
    ArrayNode results = CliJson.MAPPER.createArrayNode();
    StringBuilder text = new StringBuilder();
    boolean allValid = true;
    for (Path file : files) {
      byte[] bytes = read(file, file.toString(), StoreInput.MAX_POLICY_BYTES);
      ObjectNode result = result(file.toString(), PolicyCheck.check(bytes, supported));
      allValid &= result.path("valid").asBoolean();
      results.add(result);
      text.append(text(result));
    }
    if (json) {
      printJson(results);
    } else {
      print(text.toString());
    }
    return allValid ? 0 : Ova.FAILED;
  }

  /** The supported definitions to note against, or {@code null} without a folder (no notes). */
  static @Nullable SupportedSet definitions(
      @Nullable String option, Map<String, String> environment) {
    if (option != null) {
      return EvaluationConfiguration.definitions(option, "--definitions " + option);
    }
    String folder = EvaluationConfiguration.definitionsDir(environment);
    return folder == null
        ? null
        : EvaluationConfiguration.definitions(folder, EvaluationConfiguration.DEFINITIONS_DIR);
  }

  /** The JSON object of one file (AC-6). */
  static ObjectNode result(String file, PolicyCheck.Result check) {
    ObjectNode node = CliJson.MAPPER.createObjectNode();
    node.put("file", file);
    switch (check) {
      case PolicyCheck.Valid valid -> {
        node.put("valid", true);
        node.put("id", valid.id());
        node.put("version", valid.version());
        node.set("digest", PolicyJson.digest(valid.digest()));
        node.putArray("violations");
        node.set("notes", PolicyJson.notes(valid.notes()));
      }
      case PolicyCheck.Invalid invalid -> {
        invalidMembers(node);
        node.set("violations", PolicyJson.violations(invalid.violations()));
        node.putArray("notes");
      }
      case PolicyCheck.TooLarge tooLarge -> {
        invalidMembers(node);
        ObjectNode violation = node.putArray("violations").addObject();
        violation.put("pointer", "");
        violation.put("code", TOO_LARGE);
        node.putArray("notes");
      }
    }
    return node;
  }

  private static void invalidMembers(ObjectNode node) {
    node.put("valid", false);
    node.putNull("id");
    node.putNull("version");
    node.putNull("digest");
  }

  /** The text of one file for people (AC-4). */
  static String text(ObjectNode result) {
    StringBuilder out = new StringBuilder(result.path("file").asString());
    if (!result.path("valid").asBoolean()) {
      out.append(": invalid\n");
      out.append(PolicyTexts.violations(result.path("violations"), PolicyTexts.INDENT));
      return out.toString();
    }
    out.append(": valid\n");
    String indent = PolicyTexts.INDENT;
    out.append(indent).append("id: ").append(result.path("id").asString()).append('\n');
    out.append(indent).append("version: ").append(result.path("version").asString()).append('\n');
    out.append(indent)
        .append("digest: ")
        .append(PolicyTexts.digest(result.path("digest")))
        .append('\n');
    if (!result.path("notes").isEmpty()) {
      out.append(indent).append("notes:\n");
      out.append(PolicyTexts.notes(result.path("notes"), indent + indent));
    }
    return out.toString();
  }
}
