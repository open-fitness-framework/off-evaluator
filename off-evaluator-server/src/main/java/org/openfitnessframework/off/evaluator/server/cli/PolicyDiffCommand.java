package org.openfitnessframework.off.evaluator.server.cli;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.openfitnessframework.off.evaluator.policy.DiffResult;
import org.openfitnessframework.off.evaluator.policy.PolicyCheck;
import org.openfitnessframework.off.evaluator.policy.PolicyDiffer;
import org.openfitnessframework.off.evaluator.policy.StoreInput;
import org.openfitnessframework.off.evaluator.server.http.PolicyJson;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code ova policy diff} (PROJ-15, AC-8 to AC-11): PROJ-4's diff of two policy files, offline,
 * without a database or network.
 */
@Command(
    name = "diff",
    mixinStandardHelpOptions = true,
    sortOptions = false,
    usageHelpAutoWidth = true,
    description = {
      "Compare two trust policy files by meaning, offline, as the OVA's diff does.",
      "With --json: the diff as GET /v1/policies/sha256/{hex}/diff answers it (from, to,"
          + " samePolicy, digestsEqual, noChangeInContent, changes)."
    },
    exitCodeListHeading = "%nExit codes:%n",
    exitCodeList = {
      "0:The diff is shown, whether or not the content changed.",
      "1:A file is not a valid trust policy (its violations are shown).",
      "2:Invalid usage (not two files, a missing or unreadable file)."
    },
    footerHeading = "%nExample:%n",
    footer = {"  ova policy diff policies/main-v1.json policies/main-v2.json"})
final class PolicyDiffCommand extends PolicySubcommand {

  @Parameters(
      arity = "2",
      paramLabel = "<file>",
      description = "The old, then the new trust policy file.")
  List<Path> files = new ArrayList<>();

  @Option(names = "--json", description = "Print the diff as the API's JSON.")
  boolean json;

  PolicyDiffCommand(Map<String, String> environment, OutputStream stdout) {
    super(environment, stdout);
  }

  @Override
  String name() {
    return "ova policy diff";
  }

  @Override
  int execute() throws IOException {
    for (Path file : files) {
      readable(file, file.toString());
    }
    List<byte[]> sides = new ArrayList<>();
    boolean valid = true;
    for (Path file : files) {
      byte[] bytes = read(file, file.toString(), StoreInput.MAX_POLICY_BYTES);
      sides.add(bytes);
      PolicyCheck.Result check = PolicyCheck.check(bytes, null);
      if (!(check instanceof PolicyCheck.Valid)) {
        valid = false;
        ObjectNode result = PolicyValidateCommand.result(file.toString(), check);
        message(file + ": not a valid trust policy");
        messageLines(PolicyTexts.violations(result.path("violations"), PolicyTexts.INDENT));
      }
    }
    if (!valid) {
      return Ova.FAILED;
    }
    DiffResult result = PolicyDiffer.diff(sides.get(0), sides.get(1));
    if (!(result instanceof DiffResult.Compared compared)) {
      throw new IllegalStateException("both sides were checked");
    }
    ObjectNode diff = PolicyJson.diff(compared.diff());
    if (json) {
      printJson(diff);
    } else {
      print(PolicyTexts.diff(diff, ""));
    }
    return 0;
  }
}
