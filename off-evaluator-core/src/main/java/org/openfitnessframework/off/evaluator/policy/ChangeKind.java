package org.openfitnessframework.off.evaluator.policy;

/** What happened at a location of a diff. */
public enum ChangeKind {
  /** Only in the new policy. */
  ADDED,
  /** Only in the old policy. */
  REMOVED,
  /** In both, with another value. */
  CHANGED,
  /** An allowed definition with the same {@code id} and another digest. */
  DIGEST_CHANGED
}
