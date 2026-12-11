package org.openfitnessframework.off.evaluator.server;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/**
 * JSON stubs over HTTP or HTTPS for issuer JWKS and OFC directories. The CA and the certificate of
 * an HTTPS stub (for {@link #HOST}) are made with keytool at test time; nothing is committed.
 */
public final class JsonStubs {

  /** The host name the HTTPS certificate is made for; resolve it to the loopback address. */
  public static final String HOST = "issuer.test";

  private JsonStubs() {}

  /** An HTTPS server whose CA and certificate are made with keytool; the CA goes to caFile. */
  public static HttpsServer httpsServer(Path caFile) throws Exception {
    Path dir = java.util.Objects.requireNonNull(caFile.getParent(), "caFile");
    String password = UUID.randomUUID().toString();
    Path ca = dir.resolve("ca.p12");
    Path server = dir.resolve("server.p12");
    Path request = dir.resolve("server.csr");
    Path certificate = dir.resolve("server.pem");
    keytool(
        "-genkeypair",
        "-alias",
        "ca",
        "-keyalg",
        "EC",
        "-groupname",
        "secp256r1",
        "-dname",
        "CN=draft test CA",
        "-ext",
        "bc:c",
        "-validity",
        "2",
        "-storetype",
        "PKCS12",
        "-keystore",
        ca.toString(),
        "-storepass",
        password);
    keytool(
        "-exportcert",
        "-rfc",
        "-alias",
        "ca",
        "-keystore",
        ca.toString(),
        "-storepass",
        password,
        "-file",
        caFile.toString());
    keytool(
        "-genkeypair",
        "-alias",
        "server",
        "-keyalg",
        "EC",
        "-groupname",
        "secp256r1",
        "-dname",
        "CN=" + HOST,
        "-validity",
        "2",
        "-storetype",
        "PKCS12",
        "-keystore",
        server.toString(),
        "-storepass",
        password);
    keytool(
        "-certreq",
        "-alias",
        "server",
        "-keystore",
        server.toString(),
        "-storepass",
        password,
        "-file",
        request.toString());
    keytool(
        "-gencert",
        "-rfc",
        "-alias",
        "ca",
        "-keystore",
        ca.toString(),
        "-storepass",
        password,
        "-infile",
        request.toString(),
        "-outfile",
        certificate.toString(),
        "-ext",
        "SAN=dns:" + HOST,
        "-validity",
        "2");
    keytool(
        "-importcert",
        "-noprompt",
        "-alias",
        "ca",
        "-file",
        caFile.toString(),
        "-keystore",
        server.toString(),
        "-storepass",
        password);
    keytool(
        "-importcert",
        "-alias",
        "server",
        "-file",
        certificate.toString(),
        "-keystore",
        server.toString(),
        "-storepass",
        password);
    KeyStore store = KeyStore.getInstance("PKCS12");
    try (InputStream in = Files.newInputStream(server)) {
      store.load(in, password.toCharArray());
    }
    KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    kmf.init(store, password.toCharArray());
    SSLContext context = SSLContext.getInstance("TLS");
    context.init(kmf.getKeyManagers(), null, null);
    HttpsServer https =
        HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 50);
    https.setHttpsConfigurator(new HttpsConfigurator(context));
    return https;
  }

  private static void keytool(String... args) throws IOException, InterruptedException {
    List<String> command = new ArrayList<>();
    command.add(Path.of(System.getProperty("java.home"), "bin", "keytool").toString());
    command.addAll(List.of(args));
    Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertThat(process.waitFor()).as(output).isZero();
  }

  /** Serves JSON bodies per request target; {@code 404} for anything else. */
  public static final class Stub implements AutoCloseable {
    private final HttpServer server;
    private final Map<String, String> bodies = new ConcurrentHashMap<>();
    public final List<String> requests = new CopyOnWriteArrayList<>();

    public Stub(HttpServer server) {
      this.server = server;
      server.createContext(
          "/",
          exchange -> {
            try (exchange) {
              String target = exchange.getRequestURI().getRawPath();
              String query = exchange.getRequestURI().getRawQuery();
              if (query != null) {
                target += "?" + query;
              }
              requests.add(target);
              String body = bodies.get(target);
              if (body == null) {
                exchange.sendResponseHeaders(404, -1);
                return;
              }
              byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
              exchange.getResponseHeaders().add("Content-Type", "application/json");
              exchange.sendResponseHeaders(200, bytes.length);
              exchange.getResponseBody().write(bytes);
            }
          });
      server.start();
    }

    public int port() {
      return server.getAddress().getPort();
    }

    public void serve(String target, String body) {
      bodies.put(target, body);
    }

    @Override
    public void close() {
      server.stop(0);
    }
  }
}
