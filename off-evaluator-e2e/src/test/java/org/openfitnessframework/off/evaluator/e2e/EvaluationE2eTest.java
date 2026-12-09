package org.openfitnessframework.off.evaluator.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * PROJ-7 through the built image (AC-45, AC-46, AC-42): the definitions mounted from {@code
 * deploy/test-definitions/}, a trust policy published through the API, reports signed with keys
 * made at test time, the stub OFC serving profile and large reports. Every answer is validated
 * against {@code /openapi.json}.
 */
class EvaluationE2eTest {

  private static final String SUPPORTED = "/v1/definitions/supported";
  private static final String EVALUATIONS = "/v1/evaluations";
  private static final String POLICIES = "/v1/policies";
  private static final String RETIRE = "/v1/policies/sha256/{hex}/retire";
  private static final String BOUNDARY = "e2e-evaluation-boundary";
  private static final String MULTIPART = "multipart/form-data; boundary=" + BOUNDARY;
  private static final String REPORTS = "https://validator.example/reports/";

  private static E2eGateway gateway;
  private static E2eAppendix appendix;
  private static String org;
  private static String evaluator;
  private static String admin;
  private static String policyHex;
  private static String profileHex;

  @BeforeAll
  static void policyIsPublished() throws Exception {
    gateway = E2eGateway.get();
    appendix = new E2eAppendix();
    org = "e2e-evaluation-" + UUID.randomUUID();
    evaluator = gateway.es256(E2eGateway.claims("erin", org, List.of("ova:evaluate")));
    admin = gateway.rs256(E2eGateway.claims("alice", org, List.of("ova:policy-admin")));
    // the OVA fetches the JWKS in the background and once more for an unknown kid (at most every
    // 30 s); wait until it has the test gateway's keys
    long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
    E2eClient.Answer caller = E2eClient.get("/v1/caller", "/v1/caller", evaluator);
    while (caller.status() != 200 && System.nanoTime() < deadline) {
      Thread.sleep(2_000);
      caller = E2eClient.get("/v1/caller", "/v1/caller", evaluator);
    }
    assertThat(caller.status()).as("the OVA fetched the test gateway's JWKS").isEqualTo(200);

    E2eClient.Answer published =
        E2eClient.post(POLICIES, POLICIES, admin, "application/json", appendix.policy);
    assertThat(published.status()).as(text(published.bytes())).isEqualTo(201);
    policyHex = E2eOfc.sha256(appendix.policy);
    profileHex = E2eOfc.put(appendix.profile);
  }

  private static String text(byte[] bytes) {
    return new String(bytes, StandardCharsets.UTF_8);
  }

  private static byte[] ascii(String text) {
    return text.getBytes(StandardCharsets.US_ASCII);
  }

  private static String reportRef(String id, byte[] jws) {
    return E2eAppendix.ref(id, E2eOfc.sha256(jws));
  }

  /** A multipart body: the request part, then one file part per file. */
  private static byte[] multipart(byte[] request, List<byte[]> files) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.writeBytes(
        ascii(
            "--"
                + BOUNDARY
                + "\r\nContent-Disposition: form-data; name=\"request\"\r\n"
                + "Content-Type: application/json\r\n\r\n"));
    out.writeBytes(request);
    for (byte[] file : files) {
      out.writeBytes(
          ascii(
              "\r\n--"
                  + BOUNDARY
                  + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a.json\"\r\n"
                  + "Content-Type: application/octet-stream\r\n\r\n"));
      out.writeBytes(file);
    }
    out.writeBytes(ascii("\r\n--" + BOUNDARY + "--\r\n"));
    return out.toByteArray();
  }

  private static JsonNode evaluate(String contentType, byte[] body) {
    E2eClient.Answer answer =
        E2eClient.post(EVALUATIONS, EVALUATIONS, evaluator, contentType, body);
    assertThat(answer.status()).as(text(answer.bytes())).isEqualTo(200);
    return answer.json();
  }

  @Test
  void theListingNamesTheMountedDefinitions() {
    E2eClient.Answer answer = E2eClient.get(SUPPORTED, SUPPORTED, null);

    assertThat(answer.status()).isEqualTo(200);
    assertThat(answer.header("Cache-Control")).isEqualTo("public, max-age=300");
    JsonNode list = answer.json().path("definitions");
    assertThat(list.size()).isEqualTo(2);
    assertThat(list.get(0).path("id").asString())
        .isEqualTo("https://defs.example.org/off/attribute-completeness/1.0");
    assertThat(list.get(0).path("digest").path("value").asString())
        .isEqualTo("9e2efca934af8ac63cd33de17381b3641b0ef24031fb6eeb06e216d3099e282d");
    assertThat(list.get(0).path("support").asString()).isEqualTo("plugin");
    assertThat(list.get(1).path("id").asString())
        .isEqualTo("https://defs.example.org/off/schema-conformity/1.0");
    assertThat(list.get(1).path("support").asString()).isEqualTo("generic-only");
  }

  @Test
  void multipartWithSuppliedProfileAndReportIsFit() {
    String id = REPORTS + "fit";
    byte[] report = appendix.report(id);
    byte[] request = E2eAppendix.request(policyHex, profileHex, List.of(reportRef(id, report)));

    JsonNode body = evaluate(MULTIPART, multipart(request, List.of(report, appendix.profile)));

    JsonNode decision = body.path("decision");
    assertThat(decision.path("evaluationStatus").asString()).isEqualTo("completed");
    assertThat(decision.path("result").asString()).as(decision.toString()).isEqualTo("FIT");
    assertThat(body.path("request").path("id").asString())
        .isEqualTo("https://city.example/evaluations/2026-11-28-1");
    JsonNode record = body.path("record");
    assertThat(record.path("reports").get(0).path("status").asString()).isEqualTo("accepted");
    assertThat(record.path("trustPolicy").path("state").asString()).isEqualTo("authorized");
    assertThat(record.path("definitions").toString()).contains("plugin");
  }

  @Test
  void aJsonCallWithTheProfileFromTheOfcAndAnUnavailableReportIsNotAssessable() {
    String missing = reportRef(REPORTS + "nowhere", appendix.report(REPORTS + "nowhere"));
    byte[] request = E2eAppendix.request(policyHex, profileHex, List.of(missing));

    JsonNode body = evaluate("application/json", request);

    assertThat(body.path("decision").path("result").asString()).isEqualTo("NOT_ASSESSABLE");
    JsonNode report = body.path("record").path("reports").get(0);
    assertThat(report.path("status").asString()).isEqualTo("excluded");
    assertThat(report.path("reasons").toString()).contains("REPORT_UNAVAILABLE");
    assertThat(body.path("record").path("resolution").toString()).contains("ofc");
  }

  @Test
  void aReportOfAnUntrustedIssuerIsExcluded() {
    String id = REPORTS + "stranger";
    byte[] report = appendix.report(id, "0.987", appendix.stranger, "");
    byte[] request = E2eAppendix.request(policyHex, profileHex, List.of(reportRef(id, report)));

    JsonNode body = evaluate(MULTIPART, multipart(request, List.of(report)));

    JsonNode entry = body.path("record").path("reports").get(0);
    assertThat(entry.path("status").asString()).isEqualTo("excluded");
    assertThat(entry.path("reasons").toString()).contains("UNTRUSTED_ISSUER");
    assertThat(body.path("decision").path("result").asString()).isNotEqualTo("FIT");
  }

  @Test
  void thePluginFindsAnInvalidValue() {
    String id = REPORTS + "invalid-value";
    // 987 of 1000 records present, but the value claims half
    byte[] report = appendix.report(id, "0.5", appendix.signer, "");
    byte[] request = E2eAppendix.request(policyHex, profileHex, List.of(reportRef(id, report)));

    JsonNode body = evaluate(MULTIPART, multipart(request, List.of(report)));

    assertThat(body.toString()).contains("INVALID_VALUE");
    assertThat(body.path("decision").path("result").asString()).isNotEqualTo("FIT");
  }

  @Test
  void aRetiredPolicyVersionIsUnavailable() {
    byte[] retired = appendix.policyVersion("e2e-retired");
    E2eClient.Answer published =
        E2eClient.post(POLICIES, POLICIES, admin, "application/json", retired);
    assertThat(published.status()).isEqualTo(201);
    String hex = E2eOfc.sha256(retired);
    assertThat(E2eClient.post(RETIRE, RETIRE.replace("{hex}", hex), admin, null, null).status())
        .isEqualTo(200);
    String id = REPORTS + "retired";
    byte[] report = appendix.report(id);
    byte[] request = E2eAppendix.request(hex, profileHex, List.of(reportRef(id, report)));

    JsonNode body = evaluate(MULTIPART, multipart(request, List.of(report)));

    assertThat(body.path("decision").path("evaluationStatus").asString()).isEqualTo("error");
    assertThat(body.path("decision").path("errors").toString()).contains("POLICY_UNAVAILABLE");
    assertThat(body.path("record").path("trustPolicy").path("state").asString())
        .isEqualTo("retired");
  }

  @Test
  void ac46AThousandSuppliedReportsAreDecidedWithinTenSeconds() {
    List<byte[]> files = new ArrayList<>();
    List<String> refs = new ArrayList<>();
    for (int i = 0; i < 1_000; i++) {
      String id = REPORTS + "many-" + i;
      byte[] report = appendix.report(id);
      files.add(report);
      refs.add(reportRef(id, report));
    }
    files.add(appendix.profile);
    byte[] body = multipart(E2eAppendix.request(policyHex, profileHex, refs), files);

    long start = System.nanoTime();
    JsonNode answer = evaluate(MULTIPART, body);
    Duration took = Duration.ofNanos(System.nanoTime() - start);

    assertThat(answer.path("decision").path("result").asString()).isEqualTo("FIT");
    assertThat(answer.path("record").path("reports").size()).isEqualTo(1_000);
    assertThat(took).as("answered in " + took).isLessThan(Duration.ofSeconds(10));
  }

  /**
   * AC-42, AC-47: 8 evaluations of about 60 MiB of trusted reports and one of about 105 MiB, over
   * the default total of 64 MiB, sent together. The large one is sent a moment before the others,
   * so it is the oldest in the byte budget's order of arrival and never waits behind them; it must
   * end with the {@code RESOURCE_LIMIT} decision, never with {@code 503}.
   */
  @Test
  void ac42ConcurrentLargeEvaluationsStayWithinMemory() throws Exception {
    List<String> refs = new ArrayList<>();
    for (int i = 0; i < 7; i++) {
      String id = REPORTS + "large-" + UUID.randomUUID();
      byte[] report = appendix.largeReport(id, 15 * 1024 * 1024, appendix.signer);
      assertThat(report.length).isBetween(14 * 1024 * 1024, 16 * 1024 * 1024);
      refs.add(E2eAppendix.ref(id, E2eOfc.put(report)));
    }
    // 4 reports of 15 MiB: about 60 MiB, within the total; 7 reports: about 105 MiB, over it
    byte[] request = E2eAppendix.request(policyHex, profileHex, refs.subList(0, 4));
    byte[] overTheTotal = E2eAppendix.request(policyHex, profileHex, refs);

    AtomicBoolean running = new AtomicBoolean(true);
    AtomicInteger livezChecks = new AtomicInteger();
    AtomicReference<@Nullable String> livezFailure = new AtomicReference<>();
    Thread livez =
        Thread.ofPlatform()
            .start(() -> {
              while (running.get()) {
                try {
                  int status = E2eClient.get("/livez", "/livez", null).status();
                  if (status != 200) {
                    livezFailure.compareAndSet(null, "status " + status);
                  }
                } catch (RuntimeException | AssertionError e) {
                  livezFailure.compareAndSet(null, e.toString());
                }
                livezChecks.incrementAndGet();
                try {
                  Thread.sleep(500);
                } catch (InterruptedException e) {
                  return;
                }
              }
            });

    List<E2eClient.Answer> answers = new ArrayList<>();
    E2eClient.Answer large;
    ExecutorService pool = Executors.newFixedThreadPool(9);
    try {
      Future<E2eClient.Answer> largeCall =
          pool.submit(() ->
              E2eClient.post(
                  EVALUATIONS, EVALUATIONS, evaluator, "application/json", overTheTotal));
      Thread.sleep(300);
      List<Future<E2eClient.Answer>> calls = new ArrayList<>();
      for (int i = 0; i < 8; i++) {
        calls.add(
            pool.submit(() ->
                E2eClient.post(EVALUATIONS, EVALUATIONS, evaluator, "application/json", request)));
      }
      for (Future<E2eClient.Answer> call : calls) {
        answers.add(call.get(5, TimeUnit.MINUTES));
      }
      large = largeCall.get(5, TimeUnit.MINUTES);
    } finally {
      pool.shutdownNow();
      running.set(false);
      livez.join(10_000);
    }

    int decided = 0;
    for (E2eClient.Answer answer : answers) {
      if (answer.status() == 200) {
        decided++;
        assertThat(answer.json().path("decision").path("result").asString()).isEqualTo("FIT");
      } else {
        assertThat(answer.status()).as(text(answer.bytes())).isEqualTo(503);
        assertThat(answer.code()).isEqualTo("EVALUATION_CAPACITY");
        assertThat(answer.header("Retry-After")).isEqualTo("5");
      }
    }
    assertThat(decided).as("at least one evaluation decided").isPositive();
    assertThat(large.status()).as(text(large.bytes())).isEqualTo(200);
    JsonNode limited = large.json().path("decision");
    assertThat(limited.path("evaluationStatus").asString()).isEqualTo("error");
    assertThat(limited.path("errors").toString()).contains("RESOURCE_LIMIT");
    assertThat(large.json().path("record").path("resolution").isNull()).isTrue();
    assertThat(livezFailure.get()).as("/livez throughout").isNull();
    assertThat(livezChecks.get()).isPositive();
    assertThat(E2eClient.get("/livez", "/livez", null).status()).isEqualTo(200);
    E2eCompose.assertNoOutOfMemory();
  }
}
