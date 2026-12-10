package org.openfitnessframework.off.evaluator.server.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import org.jspecify.annotations.Nullable;
import org.slf4j.Marker;

/**
 * Lets a library's line through only at {@code WARN} or above (PROJ-13, AC-5). A turbo filter, so
 * that a library does not even build a line below {@code WARN}, whatever {@code OVA_LOG_LEVEL}
 * says; the OVA's own loggers follow {@code OVA_LOG_LEVEL} alone.
 */
public final class LibraryFilter extends TurboFilter {

  @Override
  public FilterReply decide(
      @Nullable Marker marker,
      @Nullable Logger logger,
      @Nullable Level level,
      @Nullable String format,
      Object @Nullable [] params,
      @Nullable Throwable t) {
    if (logger == null || level == null || JsonLineEncoder.isOwn(logger.getName())) {
      return FilterReply.NEUTRAL;
    }
    return level.isGreaterOrEqual(Level.WARN) ? FilterReply.NEUTRAL : FilterReply.DENY;
  }
}
