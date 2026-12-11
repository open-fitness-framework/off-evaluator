package org.openfitnessframework.off.evaluator.policy;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/** Keys and stub servers for the draft tests; everything is generated at test time. */
public final class DraftStubs {

  private DraftStubs() {}

  // --- keys --------------------------------------------------------------------------------------

  /** A public EC P-256 JWK as JSON members (without braces), with the given extra members. */
  public static String ecMembers() {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
      generator.initialize(new ECGenParameterSpec("secp256r1"));
      KeyPair pair = generator.generateKeyPair();
      ECPublicKey key = (ECPublicKey) pair.getPublic();
      return "\"kty\":\"EC\",\"crv\":\"P-256\",\"x\":\""
          + b64(key.getW().getAffineX())
          + "\",\"y\":\""
          + b64(key.getW().getAffineY())
          + "\"";
    } catch (java.security.GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  /** A JWK object of a fresh EC P-256 key with {@code kid} and extra members. */
  public static String ec(String kid, String extra) {
    return "{" + ecMembers() + ",\"kid\":\"" + kid + "\"" + extra + "}";
  }

  /** A JWK object of a fresh RSA public key. */
  public static String rsa(String kid) {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(2048);
      RSAPublicKey key = (RSAPublicKey) generator.generateKeyPair().getPublic();
      return "{\"kty\":\"RSA\",\"kid\":\""
          + kid
          + "\",\"n\":\""
          + Base64.getUrlEncoder().withoutPadding().encodeToString(key.getModulus().toByteArray())
          + "\",\"e\":\"AQAB\"}";
    } catch (java.security.GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  public static String jwks(String... keys) {
    return "{\"keys\":[" + String.join(",", keys) + "]}";
  }

  private static String b64(BigInteger value) {
    byte[] bytes = value.toByteArray();
    byte[] fixed = new byte[32];
    int from = Math.max(0, bytes.length - 32);
    System.arraycopy(bytes, from, fixed, 32 - (bytes.length - from), bytes.length - from);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(fixed);
  }

  // --- servers -------------------------------------------------------------------------------

  /** A canned answer. */
  @SuppressWarnings("ArrayRecordComponent")
  public record Reply(int status, byte[] body, long delayMillis) {
    public static Reply json(String body) {
      return new Reply(200, body.getBytes(StandardCharsets.UTF_8), 0);
    }

    public static Reply status(int status) {
      return new Reply(status, new byte[0], 0);
    }

    public Reply delayed(long millis) {
      return new Reply(status, body, millis);
    }
  }

  /** An HTTP or HTTPS stub on 127.0.0.1: answers per request target, {@code 404} otherwise. */
  public static class Stub implements AutoCloseable {
    final HttpServer server;
    public final Map<String, Reply> answers = new ConcurrentHashMap<>();
    public final List<String> requests = new CopyOnWriteArrayList<>();
    final AtomicInteger inFlight = new AtomicInteger();
    public final AtomicInteger maxInFlight = new AtomicInteger();

    /** Only delayed answers to targets with this prefix count as in flight. */
    public volatile String inFlightPrefix = "\u0000none";

    Stub() throws IOException {
      this(HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 200));
    }

    Stub(HttpServer server) {
      this(server, Executors.newVirtualThreadPerTaskExecutor());
    }

    Stub(HttpServer server, Executor executor) {
      this.server = server;
      server.setExecutor(executor);
      server.createContext("/", this::handle);
      server.start();
    }

    public int port() {
      return server.getAddress().getPort();
    }

    public Stub answer(String target, Reply reply) {
      answers.put(target, reply);
      return this;
    }

    public Stub json(String target, String body) {
      return answer(target, Reply.json(body));
    }

    public long count(String target) {
      return requests.stream().filter(target::equals).count();
    }

    private void handle(HttpExchange exchange) throws IOException {
      try (exchange) {
        {
          String target = exchange.getRequestURI().getRawPath();
          String query = exchange.getRequestURI().getRawQuery();
          if (query != null) {
            target += "?" + query;
          }
          requests.add(target);
          Reply reply = answers.get(target);
          if (reply == null) {
            exchange.sendResponseHeaders(404, -1);
            return;
          }
          boolean counted = reply.delayMillis() > 0 && target.startsWith(inFlightPrefix);
          if (counted) {
            // counted only while waiting: the client still waits for each of these answers
            maxInFlight.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
          }
          if (reply.delayMillis() > 0) {
            try {
              Thread.sleep(reply.delayMillis());
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
              return;
            } finally {
              if (counted) {
                inFlight.decrementAndGet();
              }
            }
          }
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          if (reply.body().length == 0) {
            exchange.sendResponseHeaders(reply.status(), -1);
          } else {
            exchange.sendResponseHeaders(reply.status(), reply.body().length);
            exchange.getResponseBody().write(reply.body());
          }
        }
      }
    }

    @Override
    public void close() {
      server.stop(0);
    }
  }

  /**
   * An HTTPS stub whose CA and certificate (for {@code host}) are made at test time with the JDK's
   * keytool; {@code caFile} holds the CA certificate in PEM.
   */
  public static final class TlsStub extends Stub {
    public final Path caFile;

    private TlsStub(HttpsServer server, Path caFile) {
      // platform threads: the JDK's TLS server code blocks while holding monitors, which pins
      // virtual threads to their carriers and stalls parallel handshakes
      super(server, Executors.newCachedThreadPool());
      this.caFile = caFile;
    }

    public static TlsStub start(Path dir, String host) throws Exception {
      String password = UUID.randomUUID().toString();
      Path ca = dir.resolve("ca.p12");
      Path server = dir.resolve("server.p12");
      Path request = dir.resolve("server.csr");
      Path certificate = dir.resolve("server.pem");
      Path caFile = dir.resolve("ca.pem");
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
          "CN=" + host,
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
          "SAN=dns:" + host,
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

      KeyStore keys = KeyStore.getInstance("PKCS12");
      try (InputStream in = Files.newInputStream(server)) {
        keys.load(in, password.toCharArray());
      }
      keys.deleteEntry("ca");
      KeyManagerFactory kmf =
          KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
      kmf.init(keys, password.toCharArray());
      SSLContext context = SSLContext.getInstance("TLS");
      context.init(kmf.getKeyManagers(), null, null);
      HttpsServer https =
          HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 50);
      https.setHttpsConfigurator(new HttpsConfigurator(context));
      return new TlsStub(https, caFile);
    }

    private static void keytool(String... args) throws IOException, InterruptedException {
      Path keytool = Path.of(System.getProperty("java.home"), "bin", "keytool");
      List<String> command = new ArrayList<>();
      command.add(keytool.toString());
      command.addAll(List.of(args));
      Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
      String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      assertThat(process.waitFor()).as(output).isZero();
    }
  }
}
