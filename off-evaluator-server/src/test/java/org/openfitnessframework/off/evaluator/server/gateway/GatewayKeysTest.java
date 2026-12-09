package org.openfitnessframework.off.evaluator.server.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.evaluator.fetch.FetchRules;
import org.openfitnessframework.off.evaluator.fetch.Fetcher;
import org.openfitnessframework.off.evaluator.server.MutableClock;
import org.openfitnessframework.off.evaluator.server.TestGateway;

/** AC-7 to AC-9: the JWKS cache, its refresh, the extra fetch and the maximum age. */
class GatewayKeysTest {

  private static final Instant T0 = Instant.parse("2026-12-09T10:00:00Z");

  private TestGateway gateway;
  private MutableClock clock;
  private GatewayKeys keys;

  @BeforeEach
  void setUp() {
    gateway = new TestGateway();
    clock = new MutableClock(T0);
    keys = keys(gateway.jwksUrl());
  }

  @AfterEach
  void tearDown() {
    keys.close();
    gateway.close();
  }

  private GatewayKeys keys(URI url) {
    return new GatewayKeys(
        url,
        Duration.ofHours(1),
        new Fetcher(FetchRules.of(List.of("127.0.0.1"), List.of())),
        clock);
  }

  @Test
  void anUnknownKidCausesOneExtraFetchEvery30Seconds() {
    assertThat(keys.hasUsableCopy()).isFalse();
    assertThat(keys.fetchedAt()).isEmpty();

    assertThat(keys.lookup(TestGateway.EC_KID, Algorithm.ES256))
        .isInstanceOf(GatewayKeys.Found.class);
    assertThat(gateway.fetches()).isEqualTo(1);
    assertThat(keys.fetchedAt()).hasValue(T0);
    assertThat(keys.lookup(TestGateway.RSA_KID, Algorithm.RS256))
        .isInstanceOf(GatewayKeys.Found.class);
    assertThat(gateway.fetches()).isEqualTo(1);

    assertThat(keys.lookup("unknown", Algorithm.ES256)).isInstanceOf(GatewayKeys.Unknown.class);
    assertThat(gateway.fetches()).isEqualTo(1);
    clock.advance(Duration.ofSeconds(29));
    assertThat(keys.lookup("unknown", Algorithm.ES256)).isInstanceOf(GatewayKeys.Unknown.class);
    assertThat(gateway.fetches()).isEqualTo(1);
    clock.advance(Duration.ofSeconds(1));
    assertThat(keys.lookup("unknown", Algorithm.ES256)).isInstanceOf(GatewayKeys.Unknown.class);
    assertThat(gateway.fetches()).isEqualTo(2);
    assertThat(keys.lookup(TestGateway.EC_KID, Algorithm.RS256))
        .isInstanceOf(GatewayKeys.Unknown.class);
  }

  @Test
  void aFailedFetchKeepsTheLastCopyUntilTheMaximumAge() {
    assertThat(keys.refresh()).isTrue();
    gateway.answerWith(500);
    clock.advance(Duration.ofMinutes(30));
    assertThat(keys.refresh()).isFalse();
    assertThat(keys.lookup(TestGateway.EC_KID, Algorithm.ES256))
        .isInstanceOf(GatewayKeys.Found.class);
    assertThat(keys.hasUsableCopy()).isTrue();

    clock.advance(Duration.ofMinutes(30));
    assertThat(keys.hasUsableCopy()).isFalse();
    assertThat(keys.lookup(TestGateway.EC_KID, Algorithm.ES256))
        .isInstanceOf(GatewayKeys.Unavailable.class);
    assertThat(keys.fetchedAt()).hasValue(T0);
  }

  @Test
  void refusedJwksAndRedirectsAreFailedFetches() {
    assertThat(keys.refresh()).isTrue();
    gateway.serve("{\"keys\":[{\"kty\":\"oct\",\"kid\":\"x\",\"k\":\"AAAA\"}]}");
    assertThat(keys.refresh()).isFalse();
    gateway.publish(List.of(gateway.ecKey()));
    gateway.answerWith(302);
    assertThat(keys.refresh()).isFalse();
    assertThat(keys.lookup(TestGateway.RSA_KID, Algorithm.RS256))
        .as("the first copy is still used")
        .isInstanceOf(GatewayKeys.Found.class);
  }

  @Test
  void noCopyAtAllIsUnavailable() {
    gateway.answerWith(404);
    assertThat(keys.lookup(TestGateway.EC_KID, Algorithm.ES256))
        .isInstanceOf(GatewayKeys.Unavailable.class);
    GatewayKeys refused = keys(URI.create("http://public.example/jwks.json"));
    assertThat(refused.refresh()).isFalse();
  }

  @Test
  void startsTheBackgroundFetchWithoutWaiting() throws InterruptedException {
    keys.start();
    keys.start();
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!keys.hasUsableCopy() && System.nanoTime() < deadline) {
      TimeUnit.MILLISECONDS.sleep(10);
    }
    assertThat(keys.hasUsableCopy()).isTrue();
    keys.close();
    keys.close();
  }

  @Test
  void printsUrlsWithoutQueries() {
    assertThat(GatewayKeys.printable(URI.create("https://gw.example:8443/jwks.json?token=secret")))
        .isEqualTo("https://gw.example:8443/jwks.json");
    assertThat(GatewayKeys.printable(URI.create("https://gw.example")))
        .isEqualTo("https://gw.example");
  }
}
