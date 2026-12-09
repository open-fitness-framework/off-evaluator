package org.openfitnessframework.off.evaluator.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import tools.jackson.databind.JsonNode;

/**
 * PROJ-3 AC-12 through the built image: {@code /livez}, {@code /readyz} and {@code /health}, 401
 * without the token, an OFC stand-in that answers and then is unreachable ({@code degraded}, {@code
 * /readyz} 200), and a stopped PostgreSQL ({@code /readyz} 503, {@code /health} {@code down}).
 * PostgreSQL is stopped and started again with {@code docker compose} in the project of the test
 * environment ({@code factory-test} in factory-pipelines).
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class HealthE2eTest {

  private static final String HEALTH = "/health";
  private static final String READYZ = "/readyz";
  private static final String LIVEZ = "/livez";

  /** AC-9: every probe answers within 5 seconds. */
  private static final Duration ANSWER_LIMIT = Duration.ofSeconds(5);

  private static String token;
  private static boolean databaseStopped;

  @BeforeAll
  static void standInsAreServed() throws Exception {
    token = healthToken();
    E2eOfc.get();
    // gateway-jwks is up once the OVA has fetched the test gateway's JWKS, which happens for an
    // unknown kid at once (at most every 30 s)
    E2eGateway gateway = E2eGateway.get();
    String probe = gateway.es256(E2eGateway.claims("health-probe", "org-health", null));
    long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
    while (E2eClient.get("/v1/caller", "/v1/caller", probe).status() != 200
        && System.nanoTime() < deadline) {
      Thread.sleep(2_000);
    }
  }

  @AfterAll
  static void databaseRunsAgain() throws Exception {
    if (databaseStopped) {
      compose("start", "db");
      awaitStatus(READYZ, null, 200, Duration.ofSeconds(90));
    }
  }

  /** The test value mounted as {@code HEALTH_TOKEN_FILE}; one trailing line break ignored. */
  private static String healthToken() {
    Path file =
        Path.of(
            Objects.requireNonNullElse(
                System.getenv("E2E_HEALTH_TOKEN_FILE"), "../deploy/test-secrets/health-token"));
    try {
      return Files.readString(file, StandardCharsets.UTF_8).replaceFirst("\r?\n$", "");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static E2eClient.Answer timed(String path, @Nullable String bearer) {
    long start = System.nanoTime();
    E2eClient.Answer answer = E2eClient.get(path, path, bearer);
    assertThat(Duration.ofNanos(System.nanoTime() - start)).as(path).isLessThan(ANSWER_LIMIT);
    assertThat(answer.header("Cache-Control")).as(path).isEqualTo("no-store");
    return answer;
  }

  private static E2eClient.Answer awaitStatus(
      String path, @Nullable String bearer, int status, Duration within)
      throws InterruptedException {
    return await(path, bearer, a -> a.status() == status, within);
  }

  private static E2eClient.Answer await(
      String path, @Nullable String bearer, Predicate<E2eClient.Answer> until, Duration within)
      throws InterruptedException {
    long deadline = System.nanoTime() + within.toNanos();
    E2eClient.Answer answer = timed(path, bearer);
    while (!until.test(answer) && System.nanoTime() < deadline) {
      Thread.sleep(1_000);
      answer = timed(path, bearer);
    }
    return answer;
  }

  private static String body(E2eClient.Answer answer) {
    return new String(answer.bytes(), StandardCharsets.UTF_8);
  }

  @Test
  @Order(1)
  void livezAndReadyzAnswer200WithoutDetails() {
    E2eClient.Answer livez = timed(LIVEZ, null);
    E2eClient.Answer readyz = timed(READYZ, null);

    assertThat(livez.status()).isEqualTo(200);
    assertThat(body(livez)).isEqualTo("{\"status\":\"up\"}");
    assertThat(readyz.status()).isEqualTo(200);
    assertThat(body(readyz)).isEqualTo("{\"status\":\"up\"}");
  }

  @Test
  @Order(2)
  void healthWithoutOrWithAWrongTokenIs401WithoutDetails() {
    for (String bearer : java.util.Arrays.asList(null, "wrong-" + token, token + "x")) {
      E2eClient.Answer answer = timed(HEALTH, bearer);
      assertThat(answer.status()).isEqualTo(401);
      assertThat(answer.code()).isEqualTo("HEALTH_TOKEN_REFUSED");
      assertThat(answer.header("WWW-Authenticate")).isEqualTo("Bearer");
      assertThat(body(answer)).doesNotContain(token).doesNotContain("\"checks\"");
    }
  }

  @Test
  @Order(3)
  void healthWithTheTokenListsEveryComponentAndTheImage() throws Exception {
    E2eClient.Answer answer =
        await(
            HEALTH,
            token,
            a -> "up".equals(a.json().path("status").asString()),
            Duration.ofSeconds(30));

    assertThat(answer.status()).as(body(answer)).isEqualTo(200);
    JsonNode health = answer.json();
    assertThat(health.path("status").asString()).as(body(answer)).isEqualTo("up");
    assertThat(health.path("checks").propertyNames())
        .containsExactlyInAnyOrder("db", "gateway-jwks", "ofc");
    assertThat(health.at("/checks/db/critical").asBoolean()).isTrue();
    assertThat(health.at("/checks/gateway-jwks/critical").asBoolean()).isFalse();
    assertThat(health.at("/checks/ofc/critical").asBoolean()).isFalse();
    for (String component : List.of("db", "gateway-jwks", "ofc")) {
      assertThat(health.at("/checks/" + component + "/latencyMs").isIntegralNumber())
          .as(component)
          .isTrue();
    }
    // AC-10: exactly the values the image was built with
    String image = Objects.requireNonNull(System.getenv("IMAGE"), "IMAGE (the image under test)");
    assertThat(health.path("commit").asString())
        .isEqualTo(label(image, "org.opencontainers.image.revision"));
    assertThat(health.path("version").asString())
        .isEqualTo(label(image, "org.opencontainers.image.version"));
    String sha = System.getenv("GITHUB_SHA");
    if (sha != null && !sha.isBlank()) {
      assertThat(health.path("commit").asString()).isEqualTo(sha);
    }
    // AC-13
    assertThat(body(answer)).doesNotContain(token);
  }

  @Test
  @Order(4)
  void anUnreachableOfcIsDegradedAndStillReady() throws Exception {
    E2eOfc.get().stop();

    E2eClient.Answer answer =
        await(
            HEALTH,
            token,
            a -> "down".equals(a.json().at("/checks/ofc/status").asString()),
            Duration.ofSeconds(15));

    assertThat(answer.status()).as(body(answer)).isEqualTo(200);
    assertThat(answer.json().path("status").asString()).isEqualTo("degraded");
    assertThat(answer.json().at("/checks/ofc/error").asString()).isNotBlank();
    assertThat(timed(READYZ, null).status()).isEqualTo(200);
  }

  @Test
  @Order(5)
  void aStoppedDatabaseMakesTheOvaNotReadyAndHealthDown() throws Exception {
    databaseStopped = true;
    compose("stop", "db");

    E2eClient.Answer readyz = awaitStatus(READYZ, null, 503, Duration.ofSeconds(30));
    assertThat(readyz.status()).isEqualTo(503);
    assertThat(body(readyz)).isEqualTo("{\"status\":\"down\"}");

    E2eClient.Answer health = timed(HEALTH, token);
    assertThat(health.status()).as(body(health)).isEqualTo(503);
    assertThat(health.json().path("status").asString()).isEqualTo("down");
    assertThat(health.json().at("/checks/db/status").asString()).isEqualTo("down");
    assertThat(health.json().at("/checks/db/error").asString()).isNotBlank();
    // AC-1: still live
    assertThat(timed(LIVEZ, null).status()).isEqualTo(200);
    // AC-13: no credentials in the answer
    assertThat(body(health)).doesNotContain("password").doesNotContain("jdbc:");

    compose("start", "db");
    databaseStopped = false;
    assertThat(awaitStatus(READYZ, null, 200, Duration.ofSeconds(90)).status()).isEqualTo(200);
  }

  private static String label(String image, String name) throws Exception {
    return run(List.of(
            "docker",
            "image",
            "inspect",
            "--format",
            "{{index .Config.Labels \"" + name + "\"}}",
            image))
        .strip();
  }

  private static void compose(String... args) throws Exception {
    List<String> command = new ArrayList<>();
    command.addAll(
        List.of(
            "docker",
            "compose",
            "-p",
            Objects.requireNonNullElse(System.getenv("E2E_COMPOSE_PROJECT"), "factory-test"),
            "-f",
            Objects.requireNonNullElse(
                System.getenv("E2E_COMPOSE_FILE"), "../deploy/compose.test.yml")));
    command.addAll(List.of(args));
    run(command);
  }

  private static String run(List<String> command) throws Exception {
    Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
    byte[] output = process.getInputStream().readAllBytes();
    assertThat(process.waitFor(120, TimeUnit.SECONDS)).as(command.toString()).isTrue();
    String text = new String(output, StandardCharsets.UTF_8);
    assertThat(process.exitValue()).as(command + ": " + text).isZero();
    return text;
  }
}
