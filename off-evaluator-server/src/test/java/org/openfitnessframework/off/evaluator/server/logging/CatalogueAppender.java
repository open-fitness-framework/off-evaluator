package org.openfitnessframework.off.evaluator.server.logging;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * A test appender (configured in {@code logback-test.xml}) that checks every event against the
 * catalogue (PROJ-13, AC-14); {@link CatalogueExtension} fails the test that logged an event or a
 * field the catalogue does not list.
 */
public final class CatalogueAppender extends AppenderBase<ILoggingEvent> {

  private static final EventCatalogue CATALOGUE = EventCatalogue.load();
  private static final ConcurrentLinkedQueue<String> PROBLEMS = new ConcurrentLinkedQueue<>();

  @Override
  protected void append(ILoggingEvent event) {
    PROBLEMS.addAll(CATALOGUE.check(event));
  }

  /** Takes the problems found since the last call. */
  static List<String> drain() {
    List<String> problems = new ArrayList<>();
    for (String problem = PROBLEMS.poll(); problem != null; problem = PROBLEMS.poll()) {
      problems.add(problem);
    }
    return problems;
  }
}
