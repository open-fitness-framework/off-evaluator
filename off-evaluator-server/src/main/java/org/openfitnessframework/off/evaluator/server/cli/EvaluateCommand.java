package org.openfitnessframework.off.evaluator.server.cli;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.DecisionResult;
import org.openfitnessframework.off.core.model.Evaluator;
import org.openfitnessframework.off.core.value.Timestamps;
import org.openfitnessframework.off.evaluator.definition.SupportedSet;
import org.openfitnessframework.off.evaluator.evaluate.DecisionIds;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationResult;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationService;
import org.openfitnessframework.off.evaluator.evaluate.OfflineEvaluation;
import org.openfitnessframework.off.evaluator.evaluate.PolicyFiles;
import org.openfitnessframework.off.evaluator.server.config.ConfigurationException;
import org.openfitnessframework.off.evaluator.server.config.EvaluationConfiguration;
import org.openfitnessframework.off.evaluator.server.config.HealthConfiguration;
import org.openfitnessframework.off.evaluator.server.http.EvaluationJson;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/**
 * {@code ova evaluate} (PROJ-9): evaluates a request from files with the trust policies given as
 * files, through PROJ-7's evaluation, without a database and without network access. Results go to
 * stdout, messages to stderr; no file content, policy content or key material is printed to stderr.
 */
@Command(
    name = "evaluate",
    mixinStandardHelpOptions = true,
    sortOptions = false,
    usageHelpAutoWidth = true,
    description = {
      "Evaluate a request from files, with the trust policies you choose, without a database or"
          + " network access.",
      "Settings from the environment: OVA_DEFINITIONS_DIR (when --definitions is not given),"
          + " OVA_EVALUATOR_ID, OVA_EVALUATION_MAX_TOTAL_BYTES, OVA_VERSION."
    },
    exitCodeListHeading = "%nExit codes:%n",
    exitCodeList = {
      "0:A decision was made, whatever its result (also an evaluation error).",
      "1:Internal error.",
      "2:Invalid usage or input (a file, policy, setting or definitions folder).",
      "4:With --fail-unless-fit: the result is not FIT (the decision is printed as usual)."
    },
    footerHeading = "%nExample:%n",
    footer = {
      "  ova evaluate --request request.json --policy policy.json --file profile.json"
          + " --file report.jwt --json"
    })
final class EvaluateCommand implements Callable<Integer> {

  /** Exit code with {@code --fail-unless-fit} when the result is not FIT. */
  static final int NOT_FIT = 4;

  private static final String NAME = "ova evaluate: ";

  private final Map<String, String> environment;
  private final Clock clock;
  private final Supplier<UUID> uuids;
  private final OutputStream stdout;

  @CommandLine.Spec CommandLine.Model.@Nullable CommandSpec spec;

  @Option(
      names = "--request",
      required = true,
      paramLabel = "<file>",
      description = "Read the evaluation request from this file (its bytes exactly as read).")
  @Nullable Path request;

  @Option(
      names = "--policy",
      required = true,
      paramLabel = "<file>",
      description =
          "Authorize this trust policy file (repeat for more; the assessors you trust). A request"
              + " that pins the file's digest is authorized, whatever id it pins.")
  List<Path> policies = new ArrayList<>();

  @Option(
      names = "--file",
      paramLabel = "<file>",
      description = "Supply an artifact file (profile, report), matched by its SHA-256 (repeat).")
  List<Path> files = new ArrayList<>();

  @Option(
      names = "--definitions",
      paramLabel = "<dir>",
      description = "Read the supported definitions from this folder (else OVA_DEFINITIONS_DIR).")
  @Nullable String definitions;

  @Option(
      names = "--decided-at",
      paramLabel = "<time>",
      description = "Use this decidedAt (e.g. 2026-11-28T12:00:00Z) instead of the clock.")
  @Nullable String decidedAt;

  @Option(
      names = "--json",
      description = "Print one JSON object with the members decision, request and record.")
  boolean json;

  @Option(names = "--fail-unless-fit", description = "Exit with code 4 when the result is not FIT.")
  boolean failUnlessFit;

  EvaluateCommand(
      Map<String, String> environment, Clock clock, Supplier<UUID> uuids, OutputStream stdout) {
    this.environment = Map.copyOf(environment);
    this.clock = Objects.requireNonNull(clock, "clock");
    this.uuids = Objects.requireNonNull(uuids, "uuids");
    this.stdout = Objects.requireNonNull(stdout, "stdout");
  }

  @Override
  public Integer call() {
    PrintWriter err =
        spec == null
            ? new PrintWriter(
                new java.io.OutputStreamWriter(System.err, StandardCharsets.UTF_8), true)
            : spec.commandLine().getErr();
    try {
      return evaluate();
    } catch (InputException | ConfigurationException e) {
      err.println(NAME + e.getMessage());
      return Ova.INVALID;
    } catch (RuntimeException | IOException e) {
      // the class only: a message could quote content
      err.println(NAME + "internal error: " + e.getClass().getName());
      return Ova.FAILED;
    } finally {
      err.flush();
    }
  }

  private int evaluate() throws IOException {
    Instant given = null;
    if (decidedAt != null) {
      Validation<Instant> parsed = Timestamps.parse(decidedAt, "");
      if (!parsed.isValid()) {
        throw new InputException(
            "--decided-at must be a timestamp of the form YYYY-MM-DDTHH:MM:SSZ");
      }
      given = parsed.value();
    }
    String evaluatorId = EvaluationConfiguration.evaluatorId(environment);
    long maxTotal = EvaluationConfiguration.maxTotalBytes(environment);
    SupportedSet supported = definitions();
    PolicyFiles policyFiles = policies();

    byte[] requestBytes = read(Objects.requireNonNull(request), "--request");
    List<byte[]> supplied = new ArrayList<>();
    for (Path file : files) {
      supplied.add(read(file, "--file"));
    }

    EvaluationService service =
        OfflineEvaluation.service(
            policyFiles,
            supported,
            new Evaluator(evaluatorId, HealthConfiguration.version(environment)),
            maxTotal,
            clock,
            DecisionIds.random(uuids));
    EvaluationResult result =
        service.evaluate(OfflineEvaluation.input(requestBytes, supplied, given));
    return switch (result) {
      case EvaluationResult.EvaluatedAtInFuture f ->
          throw new InputException(
              "the request's evaluatedAt is more than 60 seconds after the clock;"
                  + " pass --decided-at to evaluate it");
      case EvaluationResult.DecidedAtBeforeEvaluatedAt b ->
          throw new InputException("--decided-at is earlier than the request's evaluatedAt");
      case EvaluationResult.Decided decided -> print(decided);
    };
  }

  private int print(EvaluationResult.Decided decided) throws IOException {
    if (json) {
      stdout.write(EvaluationJson.answer(decided));
      stdout.write('\n');
    } else {
      stdout.write(
          DecisionSummary.of(decided.decision(), decided.record())
              .getBytes(StandardCharsets.UTF_8));
    }
    stdout.flush();
    boolean fit = decided.decision().result() == DecisionResult.FIT;
    return failUnlessFit && !fit ? NOT_FIT : 0;
  }

  private SupportedSet definitions() {
    if (definitions != null) {
      return EvaluationConfiguration.definitions(definitions, "--definitions " + definitions);
    }
    String folder = EvaluationConfiguration.definitionsDir(environment);
    return folder == null
        ? SupportedSet.empty()
        : EvaluationConfiguration.definitions(folder, EvaluationConfiguration.DEFINITIONS_DIR);
  }

  /** AC-3: every policy file is checked before anything is evaluated. */
  private PolicyFiles policies() {
    Map<ArtifactRef, byte[]> authorized = new LinkedHashMap<>();
    for (Path file : policies) {
      byte[] bytes = read(file, "--policy", PolicyFiles.MAX_POLICY_BYTES);
      switch (PolicyFiles.check(bytes)) {
        case PolicyFiles.Checked.Valid valid -> authorized.putIfAbsent(valid.ref(), bytes);
        case PolicyFiles.Checked.TooLarge t ->
            throw new InputException("--policy " + file + ": larger than 16 MiB");
        case PolicyFiles.Checked.Invalid invalid ->
            throw new InputException(
                "--policy " + file + ": not a trust policy: " + String.join(", ", invalid.codes()));
      }
    }
    // PROJ-14, AC-3: a pinned policy is matched by the digest of a file, whatever its pinned id
    return PolicyFiles.byDigest(authorized);
  }

  private static byte[] read(Path file, String option) {
    return read(file, option, -1);
  }

  /** Reads a file; with a limit, reads at most one byte more than it. */
  private static byte[] read(Path file, String option, int limit) {
    if (!Files.isRegularFile(file)) {
      throw new InputException(option + " " + file + ": not a readable file");
    }
    try {
      if (limit < 0) {
        return Files.readAllBytes(file);
      }
      try (var in = Files.newInputStream(file)) {
        return in.readNBytes(limit + 1);
      }
    } catch (IOException | SecurityException e) {
      throw new InputException(option + " " + file + ": cannot be read");
    }
  }

  /** A usage or input error: exit 2. */
  private static final class InputException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    InputException(String message) {
      super(message, null, false, false);
    }
  }
}
