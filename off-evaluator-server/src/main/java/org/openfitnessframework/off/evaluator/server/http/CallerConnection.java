package org.openfitnessframework.off.evaluator.server.http;

import jakarta.servlet.ServletRequest;
import java.io.IOException;
import java.nio.ByteBuffer;
import org.eclipse.jetty.ee10.servlet.ServletContextRequest;
import org.eclipse.jetty.http.HttpVersion;
import org.eclipse.jetty.io.Connection;
import org.eclipse.jetty.io.EndPoint;
import org.eclipse.jetty.util.BufferUtil;

/**
 * Watches the caller's connection while its evaluation runs, after the body has been read (EC-6).
 * Jetty does not report a closed connection while the handler is not reading, so the watch reads
 * from the connection itself without blocking: end of input means the caller has gone. Only for
 * HTTP/1.1; other connections are never seen as closed. Not thread-safe: used by the handler's
 * thread only.
 */
interface CallerConnection {

  /** A connection that is never seen as closed. */
  CallerConnection UNWATCHED =
      new CallerConnection() {
        @Override
        public boolean closed() {
          return false;
        }

        @Override
        public boolean sentMore() {
          return false;
        }
      };

  /**
   * Tells whether the caller has closed the connection; does not block.
   *
   * @return {@code true} once the caller has gone
   */
  boolean closed();

  /**
   * Tells whether the caller sent bytes after the body (a pipelined request); the watch then stops
   * and the connection must be closed after the answer, since those bytes are consumed.
   *
   * @return {@code true} if bytes followed the body
   */
  boolean sentMore();

  /**
   * The watch for the connection of a request.
   *
   * @param request the servlet request whose body has been read completely
   * @return the watch, {@link #UNWATCHED} if the connection is not HTTP/1.1 over Jetty
   */
  static CallerConnection of(ServletRequest request) {
    ServletContextRequest core = ServletContextRequest.getServletContextRequest(request);
    if (core == null) {
      return UNWATCHED;
    }
    HttpVersion version = core.getConnectionMetaData().getHttpVersion();
    if (version != HttpVersion.HTTP_1_1 && version != HttpVersion.HTTP_1_0) {
      return UNWATCHED;
    }
    Connection connection = core.getConnectionMetaData().getConnection();
    return new Http1(connection.getEndPoint());
  }

  /** Reads at most one byte at a time, without blocking. */
  final class Http1 implements CallerConnection {
    private final EndPoint endPoint;
    private final ByteBuffer probe = BufferUtil.allocate(1);
    private boolean closed;
    private boolean sentMore;

    Http1(EndPoint endPoint) {
      this.endPoint = endPoint;
    }

    @Override
    public boolean closed() {
      if (closed) {
        return true;
      }
      if (sentMore) {
        return false;
      }
      if (!endPoint.isOpen()) {
        closed = true;
        return true;
      }
      BufferUtil.clear(probe);
      try {
        int read = endPoint.fill(probe);
        if (read < 0) {
          closed = true;
        } else if (read > 0) {
          sentMore = true;
        }
      } catch (IOException e) {
        // reset by the caller
        closed = true;
      }
      return closed;
    }

    @Override
    public boolean sentMore() {
      return sentMore;
    }
  }
}
