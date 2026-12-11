package org.openfitnessframework.off.evaluator.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.openfitnessframework.off.core.jose.SoftwareSigner;

/**
 * Issuers for open trust (PROJ-12, AC-26): their JWKS served over {@code https} on {@code
 * localhost} by the E2E run. The test CA, the TLS certificate (for {@code localhost}) and every
 * issuer key are made at test time with keytool and Nimbus; nothing is committed. The CA
 * certificate is written as PEM into the given folder, for {@code OVA_FETCH_CA_FILE}.
 */
final class E2eIssuers implements AutoCloseable {

  /** The host the certificate is made for; the CLI runs with the host network. */
  static final String HOST = "localhost";

  /** The CA certificate's file name in the folder. */
  static final String CA_FILE = "issuers-ca.pem";

  private final HttpsServer server;
  private final ExecutorService executor = Executors.newCachedThreadPool();
  private final Map<String, byte[]> files = new ConcurrentHashMap<>();

  /** One issuer: its URI, the key id and the signer of its one key. */
  record Issuer(String uri, String kid, SoftwareSigner signer) {}

  private E2eIssuers(HttpsServer server) {
    this.server = server;
    server.createContext(
        "/",
        exchange -> {
          try (exchange) {
            byte[] body = files.get(exchange.getRequestURI().getRawPath());
            if (body == null) {
              exchange.sendResponseHeaders(404, -1);
              return;
            }
            exchange.getResponseHeaders().add("Content-Type", "application/jwk-set+json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
          }
        });
    // platform threads: the JDK's TLS server code blocks while holding monitors
    server.setExecutor(executor);
    server.start();
  }

  /**
   * Starts the server on a free port of the loopback address.
   *
   * @param folder where the keystores and the CA certificate ({@link #CA_FILE}) are written
   * @return the running server
   */
  static E2eIssuers start(Path folder) throws Exception {
    Path work = Files.createDirectories(folder.resolve("issuers-tls"));
    String password = UUID.randomUUID().toString();
    Path ca = work.resolve("ca.p12");
    Path keys = work.resolve("server.p12");
    Path request = work.resolve("server.csr");
    Path certificate = work.resolve("server.pem");
    Path caPem = folder.resolve(CA_FILE);
    keytool(
        "-genkeypair",
        "-alias",
        "ca",
        "-keyalg",
        "EC",
        "-groupname",
        "secp256r1",
        "-dname",
        "CN=e2e issuers CA",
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
        caPem.toString());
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
        keys.toString(),
        "-storepass",
        password);
    keytool(
        "-certreq",
        "-alias",
        "server",
        "-keystore",
        keys.toString(),
        "-storepass",
        password,
        "-file",
        request.toString());
    keytool(
        "-gencert",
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
        "-rfc",
        "-ext",
        "SAN=dns:" + HOST,
        "-validity",
        "2");
    keytool(
        "-importcert",
        "-noprompt",
        "-alias",
        "ca",
        "-keystore",
        keys.toString(),
        "-storepass",
        password,
        "-file",
        caPem.toString());
    keytool(
        "-importcert",
        "-alias",
        "server",
        "-keystore",
        keys.toString(),
        "-storepass",
        password,
        "-file",
        certificate.toString());
    KeyStore store = KeyStore.getInstance("PKCS12");
    try (InputStream in = Files.newInputStream(keys)) {
      store.load(in, password.toCharArray());
    }
    store.deleteEntry("ca");
    KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    kmf.init(store, password.toCharArray());
    SSLContext context = SSLContext.getInstance("TLS");
    context.init(kmf.getKeyManagers(), null, null);
    HttpsServer https =
        HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 64);
    https.setHttpsConfigurator(new HttpsConfigurator(context));
    return new E2eIssuers(https);
  }

  /**
   * Makes an issuer with one EC P-256 key and serves its JWKS at the issuer URI.
   *
   * @param name the last path segment of the issuer URI
   * @return the issuer
   */
  Issuer issuer(String name) throws Exception {
    String path = "/issuers/" + name;
    String uri = "https://" + HOST + ":" + server.getAddress().getPort() + path;
    String kid = "https://" + HOST + path + "#key-1";
    ECKey key =
        new ECKeyGenerator(Curve.P_256)
            .keyID(kid)
            .algorithm(JWSAlgorithm.ES256)
            .keyUse(KeyUse.SIGNATURE)
            .generate();
    files.put(
        path,
        ("{\"keys\":[" + key.toPublicJWK().toJSONString() + "]}").getBytes(StandardCharsets.UTF_8));
    return new Issuer(uri, kid, SoftwareSigner.fromPkcs8(key.toECPrivateKey().getEncoded()));
  }

  @Override
  public void close() {
    server.stop(0);
    executor.shutdownNow();
  }

  private static void keytool(String... args) throws IOException, InterruptedException {
    List<String> command = new ArrayList<>();
    command.add(Path.of(System.getProperty("java.home"), "bin", "keytool").toString());
    command.addAll(List.of(args));
    Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
    assertThat(process.exitValue()).as(output).isZero();
  }
}
