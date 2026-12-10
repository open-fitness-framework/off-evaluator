package org.openfitnessframework.off.evaluator.server.cli;

import java.io.OutputStream;
import java.util.Map;
import java.util.function.Function;
import picocli.CommandLine.Mixin;
import tools.jackson.databind.JsonNode;

/**
 * Common part of {@code ova policy draft} and {@code publish} (PROJ-15, AC-12 to AC-17): the
 * connection options, one call, and the texts for problems and unreachable OVAs.
 */
abstract class ApiCommand extends PolicySubcommand {

  @Mixin ApiOptions options = new ApiOptions();

  private final Function<ApiOptions.Connection, ApiClient> clients;

  ApiCommand(
      Map<String, String> environment,
      OutputStream stdout,
      Function<ApiOptions.Connection, ApiClient> clients) {
    super(environment, stdout);
    this.clients = clients;
  }

  /** Checks the connection options; a usage error before anything is sent. */
  final ApiOptions.Connection connection() {
    return options.connection(environment);
  }

  /** Sends the bytes unchanged. */
  final ApiClient.Reply post(ApiOptions.Connection connection, String path, byte[] body) {
    return clients.apply(connection).post(path, body);
  }

  /** The exit code and messages of a reply that is not the expected answer (AC-16, AC-17). */
  final int failure(ApiClient.Reply reply) {
    return switch (reply) {
      case ApiClient.Unreachable unreachable -> {
        message(unreachable.message());
        yield UNREACHABLE;
      }
      case ApiClient.Problem problem -> {
        problem(problem);
        yield Ova.FAILED;
      }
      case ApiClient.Answer answer -> {
        message("unexpected answer " + answer.status());
        yield UNREACHABLE;
      }
    };
  }

  /** Reports that an answer did not have the API's form. */
  final int notTheApi(ApiOptions.Connection connection, String what) {
    message(ApiClient.notTheApi(connection.base(), what));
    return UNREACHABLE;
  }

  private void problem(ApiClient.Problem problem) {
    JsonNode json = problem.json();
    String code = json.path("code").asString();
    message(
        "the OVA refused the call: "
            + problem.status()
            + " "
            + json.path("title").asString()
            + (code.isEmpty() ? "" : " (" + code + ")"));
    String indent = PolicyTexts.INDENT;
    StringBuilder out = new StringBuilder();
    if (json.hasNonNull("detail")) {
      out.append(indent).append(json.path("detail").asString()).append('\n');
    }
    if (json.path("issues").isArray()) {
      out.append(indent).append("issues:\n");
      out.append(PolicyTexts.issues(json.path("issues"), indent + indent));
    }
    if (json.path("violations").isArray()) {
      out.append(indent).append("violations:\n");
      out.append(PolicyTexts.violations(json.path("violations"), indent + indent));
    }
    if (json.path("storedDigest").isObject()) {
      out.append(indent)
          .append("stored digest: ")
          .append(PolicyTexts.digest(json.path("storedDigest")))
          .append('\n');
    }
    if (problem.retryAfter() != null) {
      out.append(indent).append("Retry-After: ").append(problem.retryAfter()).append('\n');
    }
    messageLines(out.toString());
  }
}
