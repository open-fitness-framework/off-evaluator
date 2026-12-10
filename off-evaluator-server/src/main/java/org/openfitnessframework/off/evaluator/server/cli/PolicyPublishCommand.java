package org.openfitnessframework.off.evaluator.server.cli;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.evaluator.policy.StoreInput;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code ova policy publish} (PROJ-15, AC-22 to AC-25): sends a reviewed policy file unchanged to a
 * running OVA's {@code POST v1/policies}.
 */
@Command(
    name = "publish",
    mixinStandardHelpOptions = true,
    sortOptions = false,
    usageHelpAutoWidth = true,
    description = {
      "Publish a reviewed trust policy file, unchanged, through a running OVA.",
      "Settings from the environment: OVA_API_URL, OVA_API_TOKEN_FILE, OVA_API_CA_FILE (when the"
          + " options are not given).",
      "With --json: the version's metadata as the API gives it, plus created (true when published"
          + " now, false when already stored)."
    },
    exitCodeListHeading = "%nExit codes:%n",
    exitCodeList = {
      "0:Published, or already stored.",
      "1:The OVA refused the call (its problem is shown).",
      "2:Invalid usage (a missing file, a file over 16 MiB, an option or setting); nothing was"
          + " sent.",
      "3:The OVA could not be reached, or did not answer as the API."
    },
    footerHeading = "%nExample:%n",
    footer = {
      "  OVA_API_URL=https://ova.example/ OVA_API_TOKEN_FILE=/run/secrets/ova-token"
          + " ova policy publish policies/main.json"
    })
final class PolicyPublishCommand extends ApiCommand {

  static final String PATH = "v1/policies";

  @Parameters(index = "0", paramLabel = "<file>", description = "Publish this trust policy file.")
  @Nullable Path file;

  @Option(names = "--json", description = "Print the version's metadata as JSON, with created.")
  boolean json;

  PolicyPublishCommand(
      Map<String, String> environment,
      OutputStream stdout,
      Function<ApiOptions.Connection, ApiClient> clients) {
    super(environment, stdout, clients);
  }

  @Override
  String name() {
    return "ova policy publish";
  }

  @Override
  int execute() throws IOException {
    Path policy = Objects.requireNonNull(file);
    byte[] body = read(policy, policy.toString(), StoreInput.MAX_POLICY_BYTES);
    if (body.length > StoreInput.MAX_POLICY_BYTES) {
      throw new UsageException(policy + ": larger than 16 MiB, the most the OVA stores");
    }
    ApiOptions.Connection connection = connection();

    ApiClient.Reply reply = post(connection, PATH, body);
    if (!(reply instanceof ApiClient.Answer answer)
        || (answer.status() != 200 && answer.status() != 201)) {
      return failure(reply);
    }
    JsonNode version = answer.json();
    if (!version.isObject()
        || !version.path("id").isString()
        || !version.path("version").isString()
        || !version.path("digest").path("value").isString()) {
      return notTheApi(connection, "the answer is not a policy version");
    }
    boolean created = answer.status() == 201;
    if (json) {
      ObjectNode node = ((ObjectNode) version).deepCopy();
      node.put("created", created);
      printJson(node);
    } else {
      print(
          (created ? "published\n" : "already stored\n")
              + PolicyTexts.version(version, PolicyTexts.INDENT));
    }
    return 0;
  }
}
