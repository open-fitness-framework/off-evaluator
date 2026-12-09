package org.openfitnessframework.off.evaluator.policy;

/** Where a value shown in a diff comes from. */
public enum ValueSource {
  /** Stated in the policy. */
  STATED,
  /** Omitted in the policy; the value is the specification's default (Section 8.2). */
  SPECIFICATION_DEFAULT,
  /** Omitted in the policy, and the specification has no default: no restriction. */
  NOT_SET
}
