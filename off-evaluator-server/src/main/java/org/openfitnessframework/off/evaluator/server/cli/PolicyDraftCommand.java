package org.openfitnessframework.off.evaluator.server.cli;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import tools.jackson.databind.JsonNode;

/**
 * {@code ova policy draft} (PROJ-15, AC-18 to AC-21): sends a draft request to a running OVA's
 * {@code POST v1/policies/drafts} and writes the drafted policy to a file for review.
 */
@Command(
    name = "draft",
    mixinStandardHelpOptions = true,
    sortOptions = false,
    usageHelpAutoWidth = true,
    description = {
      "Build the next policy version from a draft request through a running OVA, and write it to a"
          + " file for review.",
      "Settings from the environment: OVA_API_URL, OVA_API_TOKEN_FILE, OVA_API_CA_FILE (when the"
          + " options are not given).",
      "With --json: the whole answer (policy, notes, diff) as the API gives it."
    },
    exitCodeListHeading = "%nExit codes:%n",
    exitCodeList = {
      "0:The draft is written (and shown).",
      "1:The OVA refused the call (its problem is shown).",
      "2:Invalid usage (a missing file, option or setting); nothing was sent.",
      "3:The OVA could not be reached, or did not answer as the API."
    },
    footerHeading = "%nExample:%n",
    footer = {
      "  ova policy draft --api https://ova.example/ --token-file ~/.ova/token"
          + " --request draft-request.json --out policies/main.json"
    })
final class PolicyDraftCommand extends ApiCommand {

  static final String PATH = "v1/policies/drafts";

  @Option(
      names = "--request",
      required = true,
      paramLabel = "<file>",
      description = "Send this draft request file (its bytes exactly as read).")
  @Nullable Path request;

  @Option(
      names = "--out",
      paramLabel = "<file>",
      description = "Write the drafted policy to this file (replaced); required without --json.")
  @Nullable Path out;

  @Option(
      names = "--json",
      description = "Print the whole answer as JSON (policy, notes, diff); --out is optional.")
  boolean json;

  PolicyDraftCommand(
      Map<String, String> environment,
      OutputStream stdout,
      Function<ApiOptions.Connection, ApiClient> clients) {
    super(environment, stdout, clients);
  }

  @Override
  String name() {
    return "ova policy draft";
  }

  @Override
  int execute() throws IOException {
    Path target = out;
    if (target == null && !json) {
      throw new UsageException("--out is missing: name the file for the policy, or pass --json");
    }
    if (target != null) {
      Path folder = target.toAbsolutePath().getParent();
      if (folder == null || !Files.isDirectory(folder)) {
        throw new UsageException("--out " + target + ": the folder does not exist");
      }
      if (Files.isDirectory(target)) {
        throw new UsageException("--out " + target + ": is a folder");
      }
    }
    byte[] body = read(Objects.requireNonNull(request), "--request " + request, -1);
    ApiOptions.Connection connection = connection();

    ApiClient.Reply reply = post(connection, PATH, body);
    if (!(reply instanceof ApiClient.Answer answer) || answer.status() != 200) {
      return failure(reply);
    }
    JsonNode drafted = answer.json();
    JsonNode policy = drafted.path("policy");
    JsonNode notes = drafted.path("notes");
    if (!policy.isObject()
        || !notes.isArray()
        || !(drafted.path("diff").isObject() || drafted.path("diff").isNull())) {
      return notTheApi(connection, "the answer has no policy, notes and diff");
    }
    if (target != null) {
      try {
        Files.write(target, CliJson.indented(policy));
      } catch (IOException | SecurityException e) {
        message("--out " + target + ": cannot be written");
        return Ova.FAILED;
      }
    }
    if (json) {
      printJson(drafted);
      return 0;
    }
    StringBuilder text = new StringBuilder();
    text.append("Draft written to ").append(target).append('\n');
    if (notes.isEmpty()) {
      text.append("Notes: none\n");
    } else {
      text.append("Notes:\n").append(PolicyTexts.notes(notes, PolicyTexts.INDENT));
    }
    JsonNode diff = drafted.path("diff");
    if (diff.isObject()) {
      text.append("Diff against the base:\n").append(PolicyTexts.diff(diff, PolicyTexts.INDENT));
    } else {
      text.append("Diff: no base\n");
    }
    print(text.toString());
    return 0;
  }
}
