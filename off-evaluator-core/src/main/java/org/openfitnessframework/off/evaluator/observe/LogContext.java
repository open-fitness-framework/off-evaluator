package org.openfitnessframework.off.evaluator.observe;

import java.util.concurrent.Callable;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;

/**
 * Carries the request id into threads the core starts for one call (resolution and draft fetches),
 * so that their log lines have it as {@code requestId} (PROJ-13, AC-8). The request id is a plain
 * value passed by the caller; nothing here reads a clock or the network.
 */
public final class LogContext {

  private LogContext() {}

  /**
   * Wraps work so that it runs with the request id in the log context.
   *
   * @param requestId the request id, {@code null} for none
   * @param work the work
   * @param <T> its result
   * @return the wrapped work
   */
  public static <T> Callable<T> with(@Nullable String requestId, Callable<T> work) {
    if (!RequestId.isValid(requestId)) {
      return work;
    }
    return () -> {
      String previous = MDC.get(RequestId.LOG_KEY);
      MDC.put(RequestId.LOG_KEY, requestId);
      try {
        return work.call();
      } finally {
        restore(previous);
      }
    };
  }

  /**
   * Wraps work so that it runs with the request id in the log context.
   *
   * @param requestId the request id, {@code null} for none
   * @param work the work
   * @return the wrapped work
   */
  public static Runnable with(@Nullable String requestId, Runnable work) {
    if (!RequestId.isValid(requestId)) {
      return work;
    }
    return () -> {
      String previous = MDC.get(RequestId.LOG_KEY);
      MDC.put(RequestId.LOG_KEY, requestId);
      try {
        work.run();
      } finally {
        restore(previous);
      }
    };
  }

  /**
   * The request id of the current thread's log context.
   *
   * @return the request id, {@code null} if there is none
   */
  public static @Nullable String current() {
    String value = MDC.get(RequestId.LOG_KEY);
    return RequestId.isValid(value) ? value : null;
  }

  private static void restore(@Nullable String previous) {
    if (previous == null) {
      MDC.remove(RequestId.LOG_KEY);
    } else {
      MDC.put(RequestId.LOG_KEY, previous);
    }
  }
}
