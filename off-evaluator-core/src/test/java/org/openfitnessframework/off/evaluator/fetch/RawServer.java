package org.openfitnessframework.off.evaluator.fetch;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** A tiny HTTP server on 127.0.0.1 that answers every connection with fixed bytes. */
final class RawServer implements AutoCloseable {

  private final ServerSocket socket;
  private final Thread thread;
  final List<String> requests = new CopyOnWriteArrayList<>();

  private RawServer(byte[] answer, long delayMillis) throws IOException {
    socket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
    thread =
        Thread.ofVirtual()
            .start(() -> {
              while (!socket.isClosed()) {
                try (Socket client = socket.accept()) {
                  requests.add(readHead(client.getInputStream()));
                  if (delayMillis > 0) {
                    Thread.sleep(delayMillis);
                  }
                  OutputStream out = client.getOutputStream();
                  out.write(answer);
                  out.flush();
                } catch (IOException e) {
                  // closed
                } catch (InterruptedException e) {
                  return;
                }
              }
            });
  }

  static RawServer answering(String answer) throws IOException {
    return new RawServer(answer.getBytes(StandardCharsets.ISO_8859_1), 0);
  }

  static RawServer answering(byte[] answer) throws IOException {
    return new RawServer(answer, 0);
  }

  static RawServer slow(String answer, long delayMillis) throws IOException {
    return new RawServer(answer.getBytes(StandardCharsets.ISO_8859_1), delayMillis);
  }

  int port() {
    return socket.getLocalPort();
  }

  private static String readHead(InputStream in) throws IOException {
    ByteArrayOutputStream head = new ByteArrayOutputStream();
    int matched = 0;
    byte[] end = {'\r', '\n', '\r', '\n'};
    for (int b = in.read(); b >= 0; b = in.read()) {
      head.write(b);
      matched = b == end[matched] ? matched + 1 : (b == '\r' ? 1 : 0);
      if (matched == 4) {
        break;
      }
    }
    return head.toString(StandardCharsets.ISO_8859_1);
  }

  @Override
  public void close() throws IOException {
    socket.close();
    thread.interrupt();
  }
}
