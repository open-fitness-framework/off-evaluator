package org.openfitnessframework.off.evaluator.fetch;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code https} with a certificate made at test time by the JDK's keytool; nothing is committed.
 */
class FetcherTlsTest {

  @TempDir static Path dir;

  private static HttpsServer server;
  private static Path caFile;

  @BeforeAll
  static void startServer() throws Exception {
    String password = UUID.randomUUID().toString();
    Path store = dir.resolve("server.p12");
    caFile = dir.resolve("ca.pem");
    keytool(
        "-genkeypair",
        "-alias",
        "server",
        "-keyalg",
        "EC",
        "-groupname",
        "secp256r1",
        "-dname",
        "CN=gateway.test",
        "-ext",
        "SAN=dns:gateway.test",
        "-validity",
        "2",
        "-storetype",
        "PKCS12",
        "-keystore",
        store.toString(),
        "-storepass",
        password);
    keytool(
        "-exportcert",
        "-rfc",
        "-alias",
        "server",
        "-keystore",
        store.toString(),
        "-storepass",
        password,
        "-file",
        caFile.toString());

    KeyStore keys = KeyStore.getInstance("PKCS12");
    try (InputStream in = Files.newInputStream(store)) {
      keys.load(in, password.toCharArray());
    }
    KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    kmf.init(keys, password.toCharArray());
    SSLContext context = SSLContext.getInstance("TLS");
    context.init(kmf.getKeyManagers(), null, null);

    server = HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.setHttpsConfigurator(new HttpsConfigurator(context));
    server.createContext(
        "/jwks.json",
        exchange -> {
          byte[] body = "{\"keys\":[]}".getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    server.start();
  }

  @AfterAll
  static void stopServer() {
    server.stop(0);
  }

  private static void keytool(String... args) throws IOException, InterruptedException {
    Path keytool = Path.of(System.getProperty("java.home"), "bin", "keytool");
    List<String> command = new java.util.ArrayList<>();
    command.add(keytool.toString());
    command.addAll(List.of(args));
    Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertThat(process.waitFor()).as(output).isZero();
  }

  private static Fetcher fetcher(FetchRules rules) {
    return new Fetcher(
        rules, host -> List.of(InetAddress.getLoopbackAddress()), 1024, Duration.ofSeconds(3));
  }

  private static URI url() {
    return URI.create("https://gateway.test:" + server.getAddress().getPort() + "/jwks.json");
  }

  @Test
  void trustsTheExtraCaFile() {
    FetchRules rules = FetchRules.of(List.of("gateway.test"), FetchRules.readCertificates(caFile));

    FetchResult result = fetcher(rules).get(url(), "application/json");

    assertThat(result).isInstanceOf(FetchResult.Fetched.class);
    assertThat(new String(((FetchResult.Fetched) result).body(), StandardCharsets.UTF_8))
        .isEqualTo("{\"keys\":[]}");
    assertThat(rules.extraCertificates()).hasSize(1);
  }

  @Test
  void refusesAnUntrustedCertificate() {
    FetchRules rules = FetchRules.of(List.of("gateway.test"), List.of());

    assertThat(fetcher(rules).get(url(), "application/json"))
        .isEqualTo(new FetchResult.Failed(FetchFailure.TLS_FAILED));
  }

  @Test
  void refusesACertificateForAnotherHost() {
    FetchRules rules = FetchRules.of(List.of("other.test"), FetchRules.readCertificates(caFile));
    URI other = URI.create("https://other.test:" + server.getAddress().getPort() + "/jwks.json");

    assertThat(fetcher(rules).get(other, "application/json"))
        .isEqualTo(new FetchResult.Failed(FetchFailure.TLS_FAILED));
  }
}
