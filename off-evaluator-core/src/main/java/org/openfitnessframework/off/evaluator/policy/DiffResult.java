package org.openfitnessframework.off.evaluator.policy;

import java.util.List;
import java.util.Objects;

/** The answer to a diff: the changes, or why there are none to show. */
public sealed interface DiffResult {

  /** Which side of a diff. */
  enum Side {
    /** The first, older side. */
    OLD,
    /** The second, newer side, e.g. a candidate. */
    NEW
  }

  /**
   * Both sides are valid policies.
   *
   * @param diff the changes
   */
  record Compared(PolicyDiff diff) implements DiffResult {
    /** Checks that nothing is missing. */
    public Compared {
      Objects.requireNonNull(diff, "diff");
    }
  }

  /**
   * A side is not a valid {@code TrustPolicy}; no diff.
   *
   * @param side the side
   * @param violations all violations, as when adding
   */
  record InvalidPolicy(Side side, List<PolicyViolation> violations) implements DiffResult {
    /** Copies the list. */
    public InvalidPolicy {
      Objects.requireNonNull(side, "side");
      violations = List.copyOf(violations);
    }
  }

  /**
   * A side has more than {@link StoreInput#MAX_POLICY_BYTES} bytes; no diff.
   *
   * @param side the side
   * @param size its size
   * @param limit the limit
   */
  record TooLarge(Side side, long size, long limit) implements DiffResult {
    /** Checks that nothing is missing. */
    public TooLarge {
      Objects.requireNonNull(side, "side");
    }
  }

  /**
   * The organisation has no such stored version.
   *
   * @param side the side that names it
   */
  record NotFound(Side side) implements DiffResult {
    /** Checks that nothing is missing. */
    public NotFound {
      Objects.requireNonNull(side, "side");
    }
  }
}
