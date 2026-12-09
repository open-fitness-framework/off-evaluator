package org.openfitnessframework.off.evaluator.definition;

import java.io.Serial;

/**
 * The definitions folder or one of its files cannot be used (AC-2). The message names the file and
 * the violation code, never file content.
 */
public final class DefinitionFolderException extends Exception {

  @Serial private static final long serialVersionUID = 1L;

  /**
   * Creates the exception.
   *
   * @param message the file name and what is wrong with it
   */
  public DefinitionFolderException(String message) {
    super(message);
  }
}
