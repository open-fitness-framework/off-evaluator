package org.openfitnessframework.off.evaluator.server.cli;

/**
 * A usage or input error of an {@code ova policy} command: exit 2. Its message names the option,
 * setting or file and never quotes file content or a token.
 */
final class UsageException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  UsageException(String message) {
    super(message, null, false, false);
  }
}
