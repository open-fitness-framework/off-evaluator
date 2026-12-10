package org.openfitnessframework.off.evaluator.server.logging;

import java.util.List;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/**
 * Fails every test that logged an event or a field the catalogue does not list (PROJ-13, AC-14).
 * Registered for every test of this module through {@code META-INF/services} and {@code
 * junit-platform.properties}.
 */
public final class CatalogueExtension implements BeforeEachCallback, AfterEachCallback {

  @Override
  public void beforeEach(ExtensionContext context) {
    CatalogueAppender.drain();
  }

  @Override
  public void afterEach(ExtensionContext context) {
    List<String> problems = CatalogueAppender.drain();
    if (!problems.isEmpty()) {
      throw new AssertionError(
          "logged outside the event catalogue (logging/events.json):\n"
              + String.join("\n", problems));
    }
  }
}
