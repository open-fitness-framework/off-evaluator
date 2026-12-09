package org.openfitnessframework.off.evaluator.policy;

import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** The outcome of a policy draft call (PROJ-8). Nothing is stored in any case. */
public sealed interface DraftOutcome {

  /**
   * The number of issuers the request names, for the log; {@code 0} if it cannot be read.
   *
   * @return the count
   */
  int issuers();

  /**
   * The request breaks AC-4 or AC-5; nothing was fetched.
   *
   * @param issuers the number of entries of {@code trustedIssuers}, if it is an array
   * @param violations every violation
   */
  record InvalidRequest(int issuers, List<DraftViolation> violations) implements DraftOutcome {
    /** Copies the list. */
    public InvalidRequest {
      violations = List.copyOf(violations);
    }
  }

  /**
   * The base is not a version of the organisation; nothing was fetched.
   *
   * @param issuers the number of issuers
   */
  record BaseNotFound(int issuers) implements DraftOutcome {}

  /**
   * At least one issuer cannot be completed; no draft.
   *
   * @param issuers the number of issuers
   * @param issues every issue of every issuer, in their fixed order
   */
  record Failed(int issuers, List<DraftIssue> issues) implements DraftOutcome {
    /** Copies the list. */
    public Failed {
      issues = List.copyOf(issues);
    }
  }

  /**
   * off-core does not accept the assembled policy.
   *
   * @param issuers the number of issuers
   * @param violations every violation
   */
  record PolicyInvalid(int issuers, List<PolicyViolation> violations) implements DraftOutcome {
    /** Copies the list. */
    public PolicyInvalid {
      violations = List.copyOf(violations);
    }
  }

  /**
   * The draft.
   *
   * @param issuers the number of issuers
   * @param policy the policy, as canonical JSON (JCS) that off-core accepts
   * @param keys the number of keys in the policy
   * @param notes the notes, in their fixed order
   * @param diff the diff from the base to the draft; {@code null} without a base
   */
  // the bytes are copied in and out
  @SuppressWarnings("ArrayRecordComponent")
  record Drafted(
      int issuers, byte[] policy, int keys, List<DraftNote> notes, @Nullable PolicyDiff diff)
      implements DraftOutcome {
    /** Copies the bytes and the list. */
    public Drafted {
      policy = Objects.requireNonNull(policy, "policy").clone();
      notes = List.copyOf(notes);
    }

    @Override
    public byte[] policy() {
      return policy.clone();
    }

    @Override
    public boolean equals(Object o) {
      return o instanceof Drafted other
          && issuers == other.issuers
          && java.util.Arrays.equals(policy, other.policy)
          && keys == other.keys
          && notes.equals(other.notes)
          && Objects.equals(diff, other.diff);
    }

    @Override
    public int hashCode() {
      return Objects.hash(issuers, java.util.Arrays.hashCode(policy), keys, notes, diff);
    }

    @Override
    public String toString() {
      // never the content
      return "Drafted[issuers=" + issuers + ", keys=" + keys + ", notes=" + notes.size() + "]";
    }
  }
}
