package org.openfitnessframework.off.evaluator.server.cli;

import java.util.concurrent.Callable;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine;
import picocli.CommandLine.Command;

/** {@code ova policy} (PROJ-15): the commands for trust policies kept as files. */
@Command(
    name = "policy",
    mixinStandardHelpOptions = true,
    description = {
      "Check, compare, draft and publish trust policy files (the assessors you trust).",
      "validate and diff work offline; draft and publish call a running OVA's API."
    },
    subcommands = {
      PolicyValidateCommand.class,
      PolicyDiffCommand.class,
      PolicyDraftCommand.class,
      PolicyPublishCommand.class
    },
    exitCodeListHeading = "%nExit codes:%n",
    exitCodeList = {
      "0:Success: the result is shown.",
      "1:An invalid policy file, or the OVA refused the call.",
      "2:Invalid usage (a missing file, option or setting).",
      "3:The OVA could not be reached, or did not answer as the API."
    },
    footerHeading = "%nExample:%n",
    footer = {"  ova policy validate policy.json"})
final class PolicyCommand implements Callable<Integer> {

  @CommandLine.Spec CommandLine.Model.@Nullable CommandSpec spec;

  @Override
  public Integer call() {
    if (spec != null) {
      spec.commandLine().usage(spec.commandLine().getErr());
    }
    return Ova.INVALID;
  }
}
