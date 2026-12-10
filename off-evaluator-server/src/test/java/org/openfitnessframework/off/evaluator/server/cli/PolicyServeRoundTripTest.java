package org.openfitnessframework.off.evaluator.server.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.ByteArrayOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.evaluator.db.DatabaseMigrator;
import org.openfitnessframework.off.evaluator.server.MutableClock;
import org.openfitnessframework.off.evaluator.server.TestDatabase;
import org.openfitnessframework.off.evaluator.server.TestGateway;
import org.openfitnessframework.off.evaluator.server.TestPolicies;
import picocli.CommandLine;
import tools.jackson.databind.json.JsonMapper;

/**
 * PROJ-15, AC-19, AC-21, AC-23: {@code ova policy draft} against a running {@code ova serve} writes
 * a file that {@code ova policy validate} accepts and {@code ova policy publish} publishes
 * unchanged, then finds already stored. Gateway and issuer keys are generated at test time.
 */
class PolicyServeRoundTripTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String ISSUER = "https://issuer.test";

  @TempDir Path dir;

  private final StringWriter err = new StringWriter();

  private int run(Map<String, String> env, ByteArrayOutputStream out, String... args) {
    CommandLine line = Ova.commandLine(env, out);
    line.setErr(new PrintWriter(err, true));
    return line.execute(args);
  }

  @Test
  void aDraftWrittenToOutIsValidAndPublishedUnchanged() throws Exception {
    try (EmbeddedPostgres postgres = EmbeddedPostgres.start();
        TestGateway gateway = new TestGateway()) {
      new DatabaseMigrator().migrate(TestDatabase.settings(postgres));
      ECKey issuerKey = new ECKeyGenerator(Curve.P_256).keyID(ISSUER + "/keys#1").generate();
      gateway.publish(List.<JWK>of(gateway.ecKey(), gateway.rsaKey(), issuerKey));
      Map<String, String> serveEnv =
          new HashMap<>(TestDatabase.environment(TestDatabase.settings(postgres), dir));
      serveEnv.putAll(
          Map.of(
              "OVA_GATEWAY_ISSUER",
              TestGateway.ISSUER,
              "OVA_GATEWAY_AUDIENCE",
              TestGateway.AUDIENCE,
              "OVA_GATEWAY_JWKS_URL",
              gateway.jwksUrl().toString(),
              "OVA_FETCH_ALLOWED_HOSTS",
              "127.0.0.1"));
      Instant now = Instant.now();
      ServeCommand serve = new ServeCommand(serveEnv, new MutableClock(now));
      CommandLine serveLine = new CommandLine(serve);
      serveLine.setErr(new PrintWriter(new StringWriter(), true));
      CompletableFuture<Integer> exit =
          CompletableFuture.supplyAsync(() -> serveLine.execute("--port", "0"));
      try {
        String token =
            gateway.es256(TestGateway.claims(now, "alice", "org-cli", "ova:policy-admin"));
        String api = "http://127.0.0.1:" + waitForSignIn(serve, exit, token) + "/";
        Path tokenFile = Files.writeString(dir.resolve("token"), token + "\n");
        Map<String, String> env =
            Map.of(ApiOptions.API_URL, api, ApiOptions.TOKEN_FILE, tokenFile.toString());
        String id = "https://org.example/policies/cli";
        Path request =
            Files.writeString(
                dir.resolve("request.json"),
                "{\"id\":\""
                    + id
                    + "\",\"version\":\"1\",\"trustedIssuers\":[{\"issuer\":\""
                    + ISSUER
                    + "\",\"keys\":{\"from\":\"jwks\",\"url\":\""
                    + gateway.jwksUrl()
                    + "\"},\"allowedDefinitions\":[{\"id\":\"https://defs.example/d1\","
                    + "\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
                    + TestPolicies.sha256("d1")
                    + "\"}}]}]}");
        Path policy = dir.resolve("policy.json");

        ByteArrayOutputStream drafted = new ByteArrayOutputStream();
        assertThat(
                run(
                    env,
                    drafted,
                    "policy",
                    "draft",
                    "--request",
                    request.toString(),
                    "--out",
                    policy.toString()))
            .as(err::toString)
            .isZero();
        assertThat(drafted.toString(StandardCharsets.UTF_8))
            .contains("KEY_KID_NOT_HTTPS")
            .endsWith("Diff: no base\n");
        String written = Files.readString(policy);
        assertThat(written).startsWith("{\n  \"").endsWith("}\n");
        assertThat(JSON.readTree(written).path("trustedIssuers").get(0).path("keys").size())
            .isEqualTo(1);

        ByteArrayOutputStream validated = new ByteArrayOutputStream();
        assertThat(run(env, validated, "policy", "validate", policy.toString())).isZero();
        String digest = TestPolicies.sha256(Files.readAllBytes(policy));
        assertThat(validated.toString(StandardCharsets.UTF_8))
            .contains("digest: sha-256 " + digest);

        ByteArrayOutputStream published = new ByteArrayOutputStream();
        assertThat(run(env, published, "policy", "publish", policy.toString()))
            .as(err::toString)
            .isZero();
        assertThat(published.toString(StandardCharsets.UTF_8))
            .startsWith("published\n  id: " + id + "\n  version: 1\n  digest: sha-256 " + digest);

        ByteArrayOutputStream again = new ByteArrayOutputStream();
        assertThat(run(env, again, "policy", "publish", "--json", policy.toString())).isZero();
        assertThat(JSON.readTree(again.toByteArray()).path("created").asBoolean()).isFalse();

        // AC-16: a token without ova:policy-admin
        Path evaluator =
            Files.writeString(
                dir.resolve("evaluator"),
                gateway.es256(TestGateway.claims(now, "bob", "org-cli", "ova:evaluate")));
        Map<String, String> evaluatorEnv =
            Map.of(ApiOptions.API_URL, api, ApiOptions.TOKEN_FILE, evaluator.toString());
        assertThat(run(evaluatorEnv, new ByteArrayOutputStream(), "policy", "publish", "x"))
            .isEqualTo(2);
        assertThat(
                run(
                    evaluatorEnv,
                    new ByteArrayOutputStream(),
                    "policy",
                    "publish",
                    policy.toString()))
            .isEqualTo(1);
        assertThat(err.toString()).contains("the OVA refused the call: 403 ");
      } finally {
        serve.stop();
      }
      assertThat(exit.get(30, TimeUnit.SECONDS)).isZero();
    }
  }

  /** Waits until the server is bound and signs in with the token; returns its port. */
  private static int waitForSignIn(
      ServeCommand serve, CompletableFuture<Integer> exit, String token) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    HttpClient client = HttpClient.newHttpClient();
    while (System.nanoTime() < deadline && !exit.isDone()) {
      if (serve.boundPort() > 0) {
        HttpResponse<String> caller =
            client.send(
                HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + serve.boundPort() + "/v1/caller"))
                    .header("Authorization", "Bearer " + token)
                    .timeout(Duration.ofSeconds(10))
                    .build(),
                HttpResponse.BodyHandlers.ofString());
        if (caller.statusCode() == 200) {
          return serve.boundPort();
        }
      }
      TimeUnit.MILLISECONDS.sleep(50);
    }
    throw new IllegalStateException("the server did not sign in");
  }
}
