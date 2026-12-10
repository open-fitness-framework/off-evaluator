package org.openfitnessframework.off.evaluator.server.cli;

import java.io.PrintWriter;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.evaluator.db.DataSources;
import org.openfitnessframework.off.evaluator.db.DatabaseSettings;
import org.openfitnessframework.off.evaluator.policy.PolicyStore;
import org.openfitnessframework.off.evaluator.policy.Pseudonymisation;
import org.openfitnessframework.off.evaluator.policy.StoreInput;
import org.openfitnessframework.off.evaluator.policy.StoreUnavailableException;
import org.openfitnessframework.off.evaluator.server.config.ConfigurationException;
import org.openfitnessframework.off.evaluator.server.config.DatabaseConfiguration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code ova pseudonymise}: replace a {@code sub} in every change record of every organisation by
 * one new pseudonym (GDPR erasure, PROJ-4). The {@code sub} never appears in output or log line.
 */
@Command(
    name = "pseudonymise",
    mixinStandardHelpOptions = true,
    sortOptions = false,
    description = {
      "Replace a sub in every change record of every organisation by one new pseudonym"
          + " erased:<uuid>.",
      "Changes no policy bytes, digest or retired state. Run it once per erasure request.",
      "Reads OVA_DATABASE_URL, OVA_DATABASE_USER and OVA_DATABASE_PASSWORD_FILE.",
      "With --json, prints one object with the members pseudonym (string, null if nothing"
          + " changed), recordsChanged (number) and organisations (number).",
      "Example: ova pseudonymise --sub 8a1f0c2e-5d4b-4f7e-9c3a-2b6d8e0f1a7c"
    },
    exitCodeListHeading = "%nExit codes:%n",
    exitCodeList = {
      "0:Done, or no change record carries the sub.",
      "1:The database is unreachable or the statement failed; nothing changed.",
      "2:Invalid input or configuration; the database was not contacted."
    })
final class PseudonymiseCommand implements Callable<Integer> {

  private static final Logger LOG = LoggerFactory.getLogger(PseudonymiseCommand.class);

  private final Map<String, String> environment;
  private final Supplier<UUID> uuids;

  @CommandLine.Spec CommandLine.Model.@Nullable CommandSpec spec;

  @Option(
      names = "--sub",
      required = true,
      paramLabel = "SUB",
      description = "Pseudonymise this sub, compared exactly (case-sensitive).")
  String sub = "";

  @Option(names = "--json", description = "Print the result as one JSON object.")
  boolean json;

  PseudonymiseCommand(Map<String, String> environment, Supplier<UUID> uuids) {
    this.environment = environment;
    this.uuids = uuids;
  }

  @Override
  public Integer call() {
    CommandLine commandLine = Objects.requireNonNull(spec).commandLine();
    Optional<String> problem = StoreInput.subProblem(sub);
    if (problem.isPresent()) {
      // the problem names the rule, never the sub (PROJ-4 AC-27)
      LOG.atError().setMessage("pseudonymise.refused").addKeyValue("problem", problem.get()).log();
      return Ova.INVALID;
    }
    DatabaseSettings settings;
    try {
      settings = DatabaseConfiguration.fromEnvironment(environment);
    } catch (ConfigurationException e) {
      CommandEvents.invalid("pseudonymise", Objects.requireNonNullElse(e.getMessage(), ""));
      return Ova.INVALID;
    }
    Pseudonymisation result;
    try {
      result =
          new PolicyStore(DataSources.unpooled(settings), Clock.systemUTC(), uuids)
              .pseudonymise(sub);
    } catch (StoreUnavailableException e) {
      // the cause can quote statement parameters (the sub); only the SQL state is logged
      LOG.atError().setMessage("pseudonymise.failed").addKeyValue("sqlState", e.sqlState()).log();
      return Ova.FAILED;
    }
    print(commandLine.getOut(), result);
    LOG.atInfo()
        .setMessage("pseudonymise.completed")
        .addKeyValue("recordsChanged", result.recordsChanged())
        .addKeyValue("organisations", result.organisations())
        .addKeyValue("pseudonym", result.pseudonym())
        .log();
    return 0;
  }

  private void print(PrintWriter out, Pseudonymisation result) {
    if (json) {
      Map<String, @Nullable Object> members = new LinkedHashMap<>();
      members.put("pseudonym", result.pseudonym());
      members.put("recordsChanged", result.recordsChanged());
      members.put("organisations", result.organisations());
      out.println(JsonMapper.builder().build().writeValueAsString(members));
    } else if (result.pseudonym() == null) {
      out.println("No change record carries this sub; nothing changed.");
    } else {
      out.println("Pseudonym: " + result.pseudonym());
      out.println("Change records changed: " + result.recordsChanged());
      out.println("Organisations concerned: " + result.organisations());
    }
    out.flush();
  }
}
