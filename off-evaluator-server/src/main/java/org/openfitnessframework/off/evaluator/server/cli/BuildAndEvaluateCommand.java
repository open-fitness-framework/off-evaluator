package org.openfitnessframework.off.evaluator.server.cli;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.DecisionResult;
import org.openfitnessframework.off.core.model.Evaluator;
import org.openfitnessframework.off.core.value.Timestamps;
import org.openfitnessframework.off.evaluator.build.BuildBody;
import org.openfitnessframework.off.evaluator.build.BuildBodyReader;
import org.openfitnessframework.off.evaluator.build.BuildOutcome;
import org.openfitnessframework.off.evaluator.build.BuildPolicies;
import org.openfitnessframework.off.evaluator.build.BuildViolation;
import org.openfitnessframework.off.evaluator.build.DiscoveryRecord;
import org.openfitnessframework.off.evaluator.build.OfcDiscovery;
import org.openfitnessframework.off.evaluator.build.OpenTrustPolicies;
import org.openfitnessframework.off.evaluator.build.OpenTrustRecord;
import org.openfitnessframework.off.evaluator.build.RequestBuilder;
import org.openfitnessframework.off.evaluator.definition.SupportedSet;
import org.openfitnessframework.off.evaluator.evaluate.DecisionIds;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationResult;
import org.openfitnessframework.off.evaluator.evaluate.EvaluationService;
import org.openfitnessframework.off.evaluator.evaluate.OfflineEvaluation;
import org.openfitnessframework.off.evaluator.evaluate.PolicyAuthority;
import org.openfitnessframework.off.evaluator.evaluate.PolicyFiles;
import org.openfitnessframework.off.evaluator.fetch.Allowance;
import org.openfitnessframework.off.evaluator.fetch.FetchLocation;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;
import org.openfitnessframework.off.evaluator.fetch.HostResolver;
import org.openfitnessframework.off.evaluator.observe.CoreMetrics;
import org.openfitnessframework.off.evaluator.policy.OpenTrust;
import org.openfitnessframework.off.evaluator.resolve.Answer;
import org.openfitnessframework.off.evaluator.resolve.AskedSource;
import org.openfitnessframework.off.evaluator.resolve.Resolver;
import org.openfitnessframework.off.evaluator.resolve.ResolverSettings;
import org.openfitnessframework.off.evaluator.resolve.TrustPolicySource;
import org.openfitnessframework.off.evaluator.server.config.ConfigurationException;
import org.openfitnessframework.off.evaluator.server.config.EvaluationConfiguration;
import org.openfitnessframework.off.evaluator.server.config.FetchConfiguration;
import org.openfitnessframework.off.evaluator.server.config.HealthConfiguration;
import org.openfitnessframework.off.evaluator.server.config.ResolveConfiguration;
import org.openfitnessframework.off.evaluator.server.http.EvaluationJson;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/**
 * {@code ova build-and-evaluate} (PROJ-11, AC-27 to AC-32): builds a request through OFC discovery
 * from an input file and evaluates it with the one trust policy given as a file, or with an
 * open-trust policy generated from the issuers of the pinned reports and written to a file
 * (PROJ-12, AC-19, AC-20), locally, without a database and without a gateway. Results go to stdout,
 * messages to stderr; no file content, policy content or key material is printed to stderr.
 */
@Command(
    name = "build-and-evaluate",
    mixinStandardHelpOptions = true,
    sortOptions = false,
    usageHelpAutoWidth = true,
    description = {
      "Build a request through the OFF Catalogue's search (the profile, and every report listed for"
          + " the asset) and evaluate it with your trust policy file, or under open trust with a"
          + " policy generated from the issuers of the pinned reports, without a database or a"
          + " gateway.",
      "Settings from the environment: OVA_OFC_BASE_URL (when --ofc is not given),"
          + " OVA_FETCH_ALLOWED_HOSTS, OVA_FETCH_CA_FILE, OVA_FETCH_TIMEOUT, OVA_FETCH_PARALLELISM,"
          + " OVA_RESOLVE_DEADLINE, OVA_FETCH_MIRRORS, OVA_FETCH_ID_PREFIXES, OVA_FETCH_CACHE_BYTES,"
          + " OVA_DEFINITIONS_DIR (when --definitions is not given), OVA_EVALUATOR_ID,"
          + " OVA_EVALUATION_MAX_TOTAL_BYTES, OVA_VERSION."
    },
    exitCodeListHeading = "%nExit codes:%n",
    exitCodeList = {
      "0:A decision was made, whatever its result (also an evaluation error).",
      "1:The build was refused (the code and every issue, version or issuer on stderr), or an"
          + " internal error.",
      "2:Invalid usage, input or configuration (a file, policy, setting or definitions folder).",
      "3:The OFF Catalogue could not be reached or searched completely.",
      "4:With --fail-unless-fit: the result is not FIT (the decision is printed as usual)."
    },
    footerHeading = "%nExample:%n",
    footer = {
      "  ova build-and-evaluate --input build.json --policy policy.json"
          + " --ofc https://catalogue.example.org/ --json",
      "  ova build-and-evaluate --input build.json --open-trust --policy-out open-trust.json"
          + " --ofc https://catalogue.example.org/"
    })
final class BuildAndEvaluateCommand implements Callable<Integer> {

  /** Exit code: the build was refused (AC-31). */
  static final int REFUSED = 1;

  /** Exit code: the OFC could not be reached (AC-31). */
  static final int UNREACHABLE = 3;

  private static final String NAME = "ova build-and-evaluate: ";

  private final Map<String, String> environment;
  private final Clock clock;
  private final Supplier<UUID> uuids;
  private final OutputStream stdout;
  private final HostResolver hosts;

  @CommandLine.Spec CommandLine.Model.@Nullable CommandSpec spec;

  @Option(
      names = "--input",
      required = true,
      paramLabel = "<file>",
      description =
          "Read the build from this JSON file: subject, profile or purpose, optional scope,"
              + " evaluatedAt and id (no trustPolicy).")
  @Nullable Path input;

  @Option(
      names = "--policy",
      paramLabel = "<file>",
      description = "Pin and authorize this trust policy file (exactly one, or --open-trust).")
  List<Path> policies = new ArrayList<>();

  @Option(
      names = "--open-trust",
      description =
          "Instead of --policy: trust every issuer of the pinned reports with a usable EC P-256"
              + " key at its https issuer URI for the profile's definitions (no curated policy).")
  boolean openTrust;

  @Option(
      names = "--policy-out",
      paramLabel = "<file>",
      description =
          "With --open-trust (required there): write the generated policy's exact bytes to this"
              + " file (replaced if it exists), so that ova evaluate can re-run the decision.")
  @Nullable Path policyOut;

  @Option(
      names = "--ofc",
      paramLabel = "<url>",
      description = "Search this OFF Catalogue base URL, ending in / (else OVA_OFC_BASE_URL).")
  @Nullable String ofc;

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

  BuildAndEvaluateCommand(
      Map<String, String> environment, Clock clock, Supplier<UUID> uuids, OutputStream stdout) {
    this(environment, clock, uuids, stdout, HostResolver.SYSTEM);
  }

  BuildAndEvaluateCommand(
      Map<String, String> environment,
      Clock clock,
      Supplier<UUID> uuids,
      OutputStream stdout,
      HostResolver hosts) {
    this.environment = Map.copyOf(environment);
    this.clock = Objects.requireNonNull(clock, "clock");
    this.uuids = Objects.requireNonNull(uuids, "uuids");
    this.stdout = Objects.requireNonNull(stdout, "stdout");
    this.hosts = Objects.requireNonNull(hosts, "hosts");
  }

  @Override
  public Integer call() {
    PrintWriter err =
        spec == null
            ? new PrintWriter(
                new java.io.OutputStreamWriter(System.err, StandardCharsets.UTF_8), true)
            : spec.commandLine().getErr();
    try {
      return build(err);
    } catch (InputException | ConfigurationException e) {
      err.println(NAME + e.getMessage());
      return Ova.INVALID;
    } catch (UncheckedIOException e) {
      err.println(NAME + "--policy-out " + policyOut + ": cannot be written");
      return Ova.INVALID;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      err.println(NAME + "interrupted");
      return Ova.FAILED;
    } catch (RuntimeException | IOException e) {
      // the class only: a message could quote content
      err.println(NAME + "internal error: " + e.getClass().getName());
      return Ova.FAILED;
    } finally {
      err.flush();
    }
  }

  private int build(PrintWriter err) throws IOException, InterruptedException {
    // PROJ-12, AC-19: exactly one of --policy and --open-trust; --policy-out only with the latter
    if (openTrust ? !policies.isEmpty() : policies.size() != 1) {
      throw new InputException("give exactly one --policy, or --open-trust");
    }
    Path out = policyOut;
    if (openTrust && out == null) {
      throw new InputException("--open-trust needs --policy-out <file>");
    }
    if (!openTrust && out != null) {
      throw new InputException("--policy-out is only allowed with --open-trust");
    }
    if (out != null && !writable(out)) {
      throw new InputException("--policy-out " + out + ": cannot be written");
    }
    Instant given = null;
    if (decidedAt != null) {
      Validation<Instant> parsed = Timestamps.parse(decidedAt, "");
      if (!parsed.isValid()) {
        throw new InputException(
            "--decided-at must be a timestamp of the form YYYY-MM-DDTHH:MM:SSZ");
      }
      given = parsed.value();
    }
    Map<String, String> settings = new HashMap<>(environment);
    if (ofc != null) {
      settings.put(ResolveConfiguration.OFC_BASE_URL, ofc);
    }
    FetchRules rules = FetchConfiguration.fromEnvironment(settings);
    ResolverSettings resolverSettings = ResolveConfiguration.fromEnvironment(settings, rules);
    FetchLocation base = resolverSettings.ofc();
    if (base == null) {
      throw new InputException("no OFF Catalogue: pass --ofc <url> or set OVA_OFC_BASE_URL");
    }
    String evaluatorId = EvaluationConfiguration.evaluatorId(environment);
    long maxTotal = EvaluationConfiguration.maxTotalBytes(environment);
    SupportedSet supported = definitions();

    GeneratedPolicyFile generatedFile = new GeneratedPolicyFile();
    PolicyAuthority authority = generatedFile;
    TrustPolicySource source = generatedFile;
    BuildPolicies named = (organisation, name) -> new BuildPolicies.Lookup.NotFound();
    if (!openTrust) {
      Path policyFile = policies.getFirst();
      byte[] policyBytes = read(policyFile, "--policy", PolicyFiles.MAX_POLICY_BYTES);
      ArtifactRef policyRef =
          switch (PolicyFiles.check(policyBytes)) {
            case PolicyFiles.Checked.Valid valid -> valid.ref();
            case PolicyFiles.Checked.TooLarge t ->
                throw new InputException("--policy " + policyFile + ": larger than 16 MiB");
            case PolicyFiles.Checked.Invalid invalid ->
                throw new InputException(
                    "--policy "
                        + policyFile
                        + ": not a trust policy: "
                        + String.join(", ", invalid.codes()));
          };
      PolicyFiles policyFiles = new PolicyFiles(Set.of(policyRef), Map.of(policyRef, policyBytes));
      authority = policyFiles;
      source = policyFiles;
      named = BuildPolicies.file(policyRef, policyBytes);
    }

    Path inputFile = Objects.requireNonNull(input);
    byte[] inputBytes = read(inputFile, "--input", -1);
    Optional<JsonObject> object = BuildBodyReader.object(inputBytes);
    if (object.isEmpty()) {
      throw new InputException("--input " + inputFile + ": not a JSON object");
    }
    if (object.get().get("trustPolicy").isPresent()) {
      throw new InputException(
          "--input " + inputFile + ": has trustPolicy; the policy is the --policy file");
    }
    if (object.get().get("trust").isPresent()) {
      throw new InputException("--input " + inputFile + ": has trust; use --open-trust instead");
    }
    BuildBody body;
    switch (BuildBodyReader.read(inputBytes, false, clock, uuids)) {
      case BuildBodyReader.Read.NotAnObject n ->
          throw new InputException("--input " + inputFile + ": not a JSON object");
      case BuildBodyReader.Read.Invalid invalid -> {
        return refused(err, "BUILD_INVALID", violations(invalid.violations()));
      }
      case BuildBodyReader.Read.Valid valid ->
          body = openTrust ? valid.body().withOpenTrust() : valid.body();
    }

    Resolver resolver = new Resolver(resolverSettings, rules, hosts, source, clock, maxTotal);
    EvaluationService service =
        new EvaluationService(
            resolver,
            authority,
            supported,
            new Evaluator(evaluatorId, HealthConfiguration.version(environment)),
            clock,
            DecisionIds.random(uuids));
    RequestBuilder builder =
        new RequestBuilder(
            service,
            resolver,
            named,
            new OfcDiscovery(
                base, rules, hosts, resolverSettings.fetchTimeout(), clock, CoreMetrics.NONE),
            clock,
            new OpenTrust(rules, hosts),
            (organisation, sub, policy) -> {
              // AC-20: the file gets the exact bytes before the evaluation runs
              Path file = Objects.requireNonNull(out);
              try {
                Files.write(file, policy.bytes());
              } catch (IOException e) {
                throw new UncheckedIOException(e);
              }
              generatedFile.set(policy.ref(), policy.bytes());
              return new OpenTrustPolicies.Kept.Pinned(
                  policy.ref(), OpenTrustPolicies.Use.GENERATED);
            },
            CoreMetrics.NONE);
    BuildOutcome outcome =
        builder.build(body, OfflineEvaluation.ORGANISATION, null, given, Allowance.NONE, null);
    return switch (outcome) {
      case BuildOutcome.Decided decided ->
          print(decided.decided(), decided.discovery(), decided.openTrust());
      case BuildOutcome.OpenTrustNoIssuer none ->
          refused(err, "OPEN_TRUST_NO_ISSUER", issuers(none.issuers()));
      case BuildOutcome.OpenTrustRetired retired ->
          refused(err, "OPEN_TRUST_RETIRED", List.of("sha-256 " + retired.digest()));
      case BuildOutcome.Invalid invalid ->
          refused(err, "BUILD_INVALID", violations(invalid.violations()));
      case BuildOutcome.EvaluatedAtInFuture f ->
          refused(
              err,
              "EVALUATED_AT_IN_FUTURE",
              List.of(
                  "evaluatedAt is more than 60 seconds after the clock; pass --decided-at to"
                      + " evaluate it"));
      case BuildOutcome.DecidedAtBeforeEvaluatedAt b ->
          refused(
              err,
              "DECIDED_AT_BEFORE_EVALUATED_AT",
              List.of("--decided-at is earlier than evaluatedAt"));
      case BuildOutcome.PolicyNotFound n -> refused(err, "POLICY_NOT_FOUND", List.of());
      case BuildOutcome.PolicyRetired r -> refused(err, "POLICY_RETIRED", List.of());
      case BuildOutcome.ProfileNotFound notFound ->
          refused(err, "PROFILE_NOT_FOUND", sources(notFound.asked()));
      case BuildOutcome.ProfileAmbiguous ambiguous ->
          refused(err, "PROFILE_AMBIGUOUS", versions(ambiguous.versions()));
      case BuildOutcome.OfcNotConfigured n ->
          throw new InputException("no OFF Catalogue: pass --ofc <url> or set OVA_OFC_BASE_URL");
      case BuildOutcome.OfcUnavailable u -> {
        err.println(
            NAME
                + "OFC_UNAVAILABLE: the OFF Catalogue could not be searched completely ("
                + u.cause()
                + ")");
        yield UNREACHABLE;
      }
    };
  }

  private int refused(PrintWriter err, String code, List<String> lines) {
    err.println(NAME + code);
    for (String line : lines) {
      err.println("  " + line);
    }
    return REFUSED;
  }

  private static List<String> violations(List<BuildViolation> violations) {
    return violations.stream()
        .map(v -> (v.pointer().isEmpty() ? "(document)" : v.pointer()) + ": " + v.code())
        .toList();
  }

  private static List<String> sources(List<AskedSource> asked) {
    if (asked.isEmpty()) {
      return List.of("the OFF Catalogue lists no profile for this purpose");
    }
    List<String> lines = new ArrayList<>();
    for (AskedSource source : asked) {
      String line = source.source() + ": " + source.answer().name();
      if (source.answer() instanceof Answer.Unavailable unavailable) {
        line += " (" + unavailable.cause() + ")";
      }
      lines.add(line);
    }
    return List.copyOf(lines);
  }

  private static List<String> issuers(List<OpenTrust.IssuerOutcome> issuers) {
    if (issuers.isEmpty()) {
      return List.of("no report was pinned, so there is no issuer");
    }
    List<String> lines = new ArrayList<>();
    for (OpenTrust.IssuerOutcome issuer : issuers) {
      String line = issuer.issuer() + ": " + issuer.code();
      if (issuer.cause() != null) {
        line += " (" + issuer.cause() + ")";
      }
      lines.add(line);
    }
    return List.copyOf(lines);
  }

  /** AC-19: an existing regular file that may be written, or a new one in a writable folder. */
  private static boolean writable(Path file) {
    if (Files.exists(file)) {
      return Files.isRegularFile(file) && Files.isWritable(file);
    }
    Path parent = file.toAbsolutePath().getParent();
    return parent != null && Files.isDirectory(parent) && Files.isWritable(parent);
  }

  private static List<String> versions(List<OfcDiscovery.ListedProfile> versions) {
    return versions.stream()
        .map(p -> p.id() + " version " + p.version() + " sha-256 " + p.digest().value())
        .toList();
  }

  private int print(
      EvaluationResult.Decided decided,
      DiscoveryRecord discovery,
      @Nullable OpenTrustRecord openTrustRecord)
      throws IOException {
    if (json) {
      stdout.write(EvaluationJson.answer(decided, discovery, openTrustRecord));
      stdout.write('\n');
    } else {
      String summary =
          DecisionSummary.of(decided.decision(), decided.record())
              + "Discovery: "
              + discovery.listed()
              + " reports listed, "
              + discovery.pinned()
              + " pinned ("
              + discovery.withdrawnPinned()
              + " withdrawn), "
              + discovery.notYetValid()
              + " not yet valid, "
              + discovery.pages()
              + (discovery.pages() == 1 ? " page" : " pages")
              + (discovery.stopped() ? "; the search stopped after more than 10,000 reports" : "")
              + "\n"
              + (openTrustRecord == null ? "" : openTrustLine(openTrustRecord));
      stdout.write(summary.getBytes(StandardCharsets.UTF_8));
    }
    stdout.flush();
    boolean fit = decided.decision().result() == DecisionResult.FIT;
    return failUnlessFit && !fit ? EvaluateCommand.NOT_FIT : 0;
  }

  private String openTrustLine(OpenTrustRecord record) {
    long trusted = record.issuers().stream().filter(OpenTrust.IssuerOutcome::trusted).count();
    return "Open trust: "
        + trusted
        + " of "
        + record.issuers().size()
        + " issuers trusted, "
        + record.notes().size()
        + " keys left out; policy written to "
        + policyOut
        + "\n";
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
