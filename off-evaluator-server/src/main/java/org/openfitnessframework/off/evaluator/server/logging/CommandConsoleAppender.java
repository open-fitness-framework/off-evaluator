package org.openfitnessframework.off.evaluator.server.logging;

import ch.qos.logback.core.OutputStreamAppender;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;

/**
 * Writes log lines to the console the command chose (PROJ-13, AC-1, AC-2): {@code System.err} when
 * the system property {@link #TARGET} is {@code System.err}, otherwise {@code System.out}.
 *
 * <p>The console is chosen at every write, not when Logback is configured: Logback may start while
 * classes load, before the entry point has set the property.
 *
 * @param <E> the event type
 */
public final class CommandConsoleAppender<E> extends OutputStreamAppender<E> {

  /**
   * System property naming the console of the log lines: {@code System.out} or {@code System.err}.
   */
  public static final String TARGET = "ova.log.target";

  @Override
  public void start() {
    setOutputStream(new SelectedConsole());
    super.start();
  }

  /** The console the property names now. */
  static PrintStream console() {
    return "System.err".equals(System.getProperty(TARGET)) ? System.err : System.out;
  }

  /** Delegates to {@link #console()}; never closes the console. */
  private static final class SelectedConsole extends OutputStream {
    @Override
    public void write(int b) {
      console().write(b);
    }

    @Override
    public void write(byte[] b, int off, int len) {
      console().write(b, off, len);
    }

    @Override
    public void flush() {
      console().flush();
    }

    @Override
    public void close() throws IOException {
      flush();
    }
  }
}
