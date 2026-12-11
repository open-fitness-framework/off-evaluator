package org.openfitnessframework.off.evaluator.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.openfitnessframework.off.evaluator.e2e.DecisionComparison.Limitations;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * PROJ-14: the specification's documented decisions reproduced by the running OVA against the
 * example OFC (AC-9 to AC-16). Runs only when {@code OVA_EXAMPLES_DIR} names the {@code
 * spec/0.3/examples} folder of the pinned off-specification checkout; {@code
 * .github/scripts/run-examples} sets it up. Every call becomes one row of the summary ({@code
 * OVA_EXAMPLES_SUMMARY}, Markdown); the test fails once at the end if any call differs.
 *
 * <p>Environment: {@code BASE_URL} (the OVA), {@code OVA_EXAMPLES_DIR}, {@code
 * OVA_EXAMPLES_OFC_URL} (the example OFC as this process reaches it, for the independent {@code
 * notYetValid} count), {@code OVA_EXAMPLES_SUMMARY} (optional). Tokens are signed with keys made at
 * run time by {@link E2eGateway}.
 */
@EnabledIfEnvironmentVariable(named = "OVA_EXAMPLES_DIR", matches = ".+")
class SpecificationExamplesE2eTest {

  private static final String POLICIES = "/v1/policies";
  private static final String CONTENT = "/v1/policies/sha256/{hex}/content";
  private static final String EVALUATIONS = "/v1/evaluations";
  private static final String BUILD = "/v1/evaluations:build";

  /** The one organisation of the run (AC-9); a re-run against the same database is fine (EC-2). */
  private static final String ORGANISATION = "off-examples";

  private static final HttpClient HTTP =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

  /** A documented request with its expected decision. */
  private record Example(String folder, String request, String expected, Limitations rule) {
    String name() {
      return folder + "/" + request;
    }
  }

  /** The six documented requests (AC-10). */
  private static final List<Example> EXAMPLES =
      List.of(
          new Example("appendix-a", "request.json", "expected-decision.json", Limitations.EQUAL),
          guide("inspire-road-network", "2026-03-23-geobasis-tn-ro.json"),
          guide("inspire-road-network", "2026-05-15-geobasis-tn-ro.json"),
          guide("tree-vitality-orthoimagery", "2026-11-16-a.json"),
          guide("tree-vitality-orthoimagery", "2026-11-16-b.json"),
          guide("tree-vitality-orthoimagery", "2026-11-27-a.json"));

  private static final List<String> CLINICAL_TRIAL =
      List.of("aur-301-2026-11-13.json", "aur-301-2026-11-20.json");

  private static Example guide(String folder, String file) {
    return new Example(
        folder, "requests/" + file, "expected-decisions/" + file, Limitations.AFTER_FIRST);
  }

  /** One call in the summary (AC-16). */
  private record Row(
      String example, String kind, String expected, String actual, List<String> differences) {
    boolean passed() {
      return differences.isEmpty();
    }
  }

  private final List<Row> rows = new ArrayList<>();
  private final Path dir = Path.of(Objects.requireNonNull(System.getenv("OVA_EXAMPLES_DIR")));

  @Test
  void theDocumentedDecisionsAreReproduced() throws IOException {
    E2eGateway gateway = E2eGateway.get();
    String admin =
        gateway.es256(
            E2eGateway.claims("examples-admin", ORGANISATION, List.of("ova:policy-admin")));
    String evaluator =
        gateway.es256(E2eGateway.claims("examples-run", ORGANISATION, List.of("ova:evaluate")));

    // AC-9: the three policies with their exact bytes, digests as the requests pin them
    for (String folder :
        Set.of("appendix-a", "inspire-road-network", "tree-vitality-orthoimagery")) {
      publish(folder, admin);
    }

    for (Example example : EXAMPLES) {
      supplied(example, evaluator);
    }
    for (Example example : EXAMPLES) {
      built(example, evaluator);
    }
    for (String file : CLINICAL_TRIAL) {
      clinicalTrial(file, evaluator);
    }

    String summary = summary();
    System.out.println(summary);
    String target = System.getenv("OVA_EXAMPLES_SUMMARY");
    if (target != null && !target.isBlank()) {
      Files.writeString(Path.of(target), summary, StandardCharsets.UTF_8);
    }
    assertThat(rows).hasSize(14);
    assertThat(rows.stream().filter(r -> !r.passed()).map(Row::example).toList())
        .as("calls that differ from the specification (see the summary)")
        .isEmpty();
  }

  // --- AC-9 --------------------------------------------------------------------------------------

  private void publish(String folder, String admin) throws IOException {
    byte[] policy = Files.readAllBytes(dir.resolve(folder).resolve("trust-policy.json"));
    String hex = sha256(policy);
    E2eClient.Answer answer = E2eClient.post(POLICIES, POLICIES, admin, "application/json", policy);
    assertThat(answer.status()).as(folder + ": publish (201, or 200 on a re-run)").isIn(200, 201);
    assertThat(answer.json().path("digest").path("value").asString()).isEqualTo(hex);
    assertThat(E2eClient.get(CONTENT, CONTENT.replace("{hex}", hex), admin).bytes())
        .as(folder + ": stored with its exact bytes")
        .isEqualTo(policy);
    for (Example example : EXAMPLES) {
      if (example.folder().equals(folder)) {
        JsonNode request = E2eClient.JSON.readTree(read(example.folder(), example.request()));
        assertThat(request.path("trustPolicy").path("digest").path("value").asString())
            .as(example.name() + ": the pinned policy digest is the published one")
            .isEqualTo(hex);
      }
    }
  }

  // --- AC-10 to AC-12 ----------------------------------------------------------------------------

  private void supplied(Example example, String evaluator) {
    List<String> differences = new ArrayList<>();
    String actualResult = "no answer";
    JsonNode expected = E2eClient.JSON.readTree(read(example.folder(), example.expected()));
    try {
      byte[] bytes = read(example.folder(), example.request());
      JsonNode request = E2eClient.JSON.readTree(bytes);
      E2eClient.Answer answer =
          E2eClient.post(
              EVALUATIONS,
              EVALUATIONS + "?decidedAt=" + query(expected.path("decidedAt").asString()),
              evaluator,
              "application/json",
              bytes);
      if (answer.status() != 200) {
        rows.add(row(example.name(), "supplied", expected, "HTTP " + answer.status(), List.of("")));
        return;
      }
      JsonNode decision = answer.json().path("decision");
      actualResult = result(decision);
      differences.addAll(
          DecisionComparison.supplied(
              expected, decision, request.path("id").asString(), example.rule()));
      JsonNode record = answer.json().path("record");
      differences.addAll(resolvedFromTheirSources(record));
    } catch (AssertionError | RuntimeException e) {
      differences.add("(" + oneLine(e.getMessage()) + ")");
    }
    rows.add(row(example.name(), "supplied", expected, actualResult, differences));
  }

  /** AC-12: every pinned artifact resolved, reports from the OFC, the policy from the store. */
  private static List<String> resolvedFromTheirSources(JsonNode record) {
    List<String> differences = new ArrayList<>();
    JsonNode artifacts = record.path("resolution").path("artifacts");
    if (!artifacts.isArray() || artifacts.isEmpty()) {
      differences.add("/record/resolution/artifacts");
    }
    for (int i = 0; i < artifacts.size(); i++) {
      JsonNode artifact = artifacts.get(i);
      String at = "/record/resolution/artifacts/" + i;
      if (!artifact.path("outcome").asString().equals("resolved")) {
        differences.add(at + "/outcome");
        continue;
      }
      String role = artifact.path("role").asString();
      String source = artifact.path("source").asString();
      if ((role.equals("report") && !source.equals("ofc"))
          || (role.equals("trustPolicy") && !source.equals("policy-store"))) {
        differences.add(at + "/source");
      }
    }
    if (!record.path("trustPolicy").path("state").asString().equals("authorized")) {
      differences.add("/record/trustPolicy/state");
    }
    JsonNode reports = record.path("reports");
    for (int i = 0; i < reports.size(); i++) {
      if (reports.get(i).path("status").asString().equals("not-checked")) {
        differences.add("/record/reports/" + i + "/status");
      }
    }
    return differences;
  }

  // --- AC-13, AC-14 ------------------------------------------------------------------------------

  private void built(Example example, String evaluator) {
    List<String> differences = new ArrayList<>();
    String actualResult = "no answer";
    JsonNode expected = E2eClient.JSON.readTree(read(example.folder(), example.expected()));
    try {
      JsonNode documented = E2eClient.JSON.readTree(read(example.folder(), example.request()));
      JsonNode policy = E2eClient.JSON.readTree(read(example.folder(), "trust-policy.json"));
      ObjectNode body = E2eClient.JSON.createObjectNode();
      body.set("subject", documented.path("subject"));
      body.set("scope", documented.path("scope"));
      body.set("purpose", documented.path("purpose"));
      body.set("evaluatedAt", documented.path("evaluatedAt"));
      ObjectNode trustPolicy = body.putObject("trustPolicy");
      trustPolicy.put("id", policy.path("id").asString());
      trustPolicy.set("digest", documented.path("trustPolicy").path("digest"));
      E2eClient.Answer answer =
          E2eClient.post(
              BUILD,
              BUILD + "?decidedAt=" + query(expected.path("decidedAt").asString()),
              evaluator,
              "application/json",
              E2eClient.JSON.writeValueAsBytes(body));
      if (answer.status() != 200) {
        rows.add(row(example.name(), "built", expected, "HTTP " + answer.status(), List.of("")));
        return;
      }
      JsonNode decision = answer.json().path("decision");
      actualResult = result(decision);
      String assetId = documented.path("subject").path("assetId").asString();
      differences.addAll(DecisionComparison.built(expected, decision, assetId));

      // AC-14: the same pins as the documented request
      JsonNode built = answer.json().path("request");
      if (!built.path("profile").path("digest").equals(documented.path("profile").path("digest"))) {
        differences.add("/request/profile/digest");
      }
      if (!built
          .path("trustPolicy")
          .path("digest")
          .equals(documented.path("trustPolicy").path("digest"))) {
        differences.add("/request/trustPolicy/digest");
      }
      Set<String> builtReports = reportDigests(built);
      Set<String> documentedReports = reportDigests(documented);
      if (!builtReports.equals(documentedReports)) {
        differences.add("/request/reportResources");
      }
      JsonNode discovery = answer.json().path("record").path("discovery");
      if (!discovery.path("profile").path("by").asString().equals("purpose")) {
        differences.add("/record/discovery/profile/by");
      }
      if (discovery.path("reports").path("pinned").asInt() != documentedReports.size()) {
        differences.add("/record/discovery/reports/pinned");
      }
      int notYetValid =
          notYetValid(assetId, Instant.parse(documented.path("evaluatedAt").asString()));
      if (example.name().equals("inspire-road-network/requests/2026-03-23-geobasis-tn-ro.json")
          && notYetValid != 1) {
        differences.add("(the example OFC lists " + notYetValid + " later reports, expected 1)");
      }
      if (discovery.path("reports").path("notYetValid").asInt() != notYetValid) {
        differences.add("/record/discovery/reports/notYetValid");
      }
    } catch (AssertionError | RuntimeException e) {
      differences.add("(" + oneLine(e.getMessage()) + ")");
    }
    rows.add(row(example.name(), "built", expected, actualResult, differences));
  }

  private static Set<String> reportDigests(JsonNode request) {
    Set<String> digests = new TreeSet<>();
    for (JsonNode ref : request.path("reportResources")) {
      digests.add(
          ref.path("digest").path("algorithm").asString()
              + ":"
              + ref.path("digest").path("value").asString());
    }
    return digests;
  }

  /**
   * The asset's reports in the example OFC whose {@code validFrom} is after {@code evaluatedAt},
   * counted from the OFC's own listing, independently of the OVA (AC-14).
   */
  private static int notYetValid(String assetId, Instant evaluatedAt) {
    String base =
        Objects.requireNonNull(System.getenv("OVA_EXAMPLES_OFC_URL"), "OVA_EXAMPLES_OFC_URL");
    String url =
        base.replaceAll("/+$", "")
            + "/v1/reports?assetId="
            + query(assetId)
            + "&withdrawn=include&limit=1000";
    int count = 0;
    while (url != null) {
      JsonNode page = E2eClient.JSON.readTree(fetch(url));
      for (JsonNode item : page.path("items")) {
        if (Instant.parse(item.path("validFrom").asString()).isAfter(evaluatedAt)) {
          count++;
        }
      }
      url = null;
      JsonNode next = page.path("next");
      if (next.isString()) {
        // the OFC's next page: a cursor, or a link carrying it as the query parameter cursor
        String cursor = next.asString();
        int at = cursor.indexOf("cursor=");
        if (at >= 0) {
          cursor =
              java.net.URLDecoder.decode(
                  cursor.substring(at + "cursor=".length()).split("&", 2)[0],
                  StandardCharsets.UTF_8);
        }
        url =
            base.replaceAll("/+$", "")
                + "/v1/reports?assetId="
                + query(assetId)
                + "&withdrawn=include&limit=1000&cursor="
                + query(cursor);
      }
    }
    return count;
  }

  private static byte[] fetch(String url) {
    try {
      HttpResponse<byte[]> response =
          HTTP.send(
              HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30)).build(),
              HttpResponse.BodyHandlers.ofByteArray());
      assertThat(response.statusCode()).as("GET " + url).isEqualTo(200);
      return response.body();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  // --- AC-15 -------------------------------------------------------------------------------------

  private void clinicalTrial(String file, String evaluator) {
    String name = "clinical-trial-submission/requests/" + file;
    String expected = "error: 3 × UNSUPPORTED_EXTENSION";
    List<String> differences = new ArrayList<>();
    String actualResult = "no answer";
    try {
      byte[] bytes = read("clinical-trial-submission", "requests/" + file);
      E2eClient.Answer answer =
          E2eClient.post(EVALUATIONS, EVALUATIONS, evaluator, "application/json", bytes);
      if (answer.status() != 200) {
        rows.add(new Row(name, "clinical trial", expected, "HTTP " + answer.status(), List.of("")));
        return;
      }
      JsonNode decision = answer.json().path("decision");
      actualResult = result(decision);
      if (!decision.path("evaluationStatus").asString().equals("error")) {
        differences.add("/evaluationStatus");
      }
      if (!decision.path("result").isNull()) {
        differences.add("/result");
      }
      JsonNode errors = decision.path("errors");
      if (errors.size() != 3) {
        differences.add("/errors");
      }
      for (int i = 0; i < errors.size(); i++) {
        if (!errors.get(i).path("code").asString().equals("UNSUPPORTED_EXTENSION")) {
          differences.add("/errors/" + i + "/code");
        }
      }
      // one error per declared extension (E1, E2, E4)
      JsonNode declared = E2eClient.JSON.readTree(bytes).path("requiredExtensions");
      for (int i = 0; i < declared.size(); i++) {
        String uri = declared.get(i).asString();
        String pointer = "/requiredExtensions/" + i + "\"";
        int naming = 0;
        for (JsonNode error : errors) {
          String message = error.path("message").asString();
          if (message.contains(uri) || message.contains(pointer)) {
            naming++;
          }
        }
        if (naming != 1) {
          differences.add("(" + naming + " errors name " + uri + ")");
        }
      }
      JsonNode record = answer.json().path("record");
      if (!record.path("reports").isArray() || !record.path("reports").isEmpty()) {
        differences.add("/record/reports");
      }
      JsonNode artifacts = record.path("resolution").path("artifacts");
      for (int i = 0; i < artifacts.size(); i++) {
        if (artifacts.get(i).path("outcome").asString().equals("resolved")) {
          differences.add("/record/resolution/artifacts/" + i + "/outcome");
        }
      }
    } catch (AssertionError | RuntimeException e) {
      differences.add("(" + oneLine(e.getMessage()) + ")");
    }
    rows.add(new Row(name, "clinical trial", expected, actualResult, differences));
  }

  // --- AC-16 -------------------------------------------------------------------------------------

  private static Row row(
      String example, String kind, JsonNode expected, String actual, List<String> differences) {
    return new Row(example, kind, result(expected), actual, differences);
  }

  /** {@code result}, or {@code error} with the error codes. */
  static String result(JsonNode decision) {
    if (decision.path("result").isString()) {
      return decision.path("result").asString();
    }
    Map<String, Integer> codes = new java.util.TreeMap<>();
    for (JsonNode error : decision.path("errors")) {
      codes.merge(error.path("code").asString(), 1, Integer::sum);
    }
    List<String> parts = new ArrayList<>();
    codes.forEach((code, n) -> parts.add(n + " × " + code));
    return "error: " + String.join(", ", parts);
  }

  private String summary() {
    StringBuilder out = new StringBuilder();
    long failed = rows.stream().filter(r -> !r.passed()).count();
    out.append("## Specification examples (PROJ-14)\n\n")
        .append(rows.size() - failed)
        .append(" of ")
        .append(rows.size())
        .append(" calls reproduce the specification.\n\n")
        .append("| Example | Call | Expected | Actual | Outcome | Differing members |\n")
        .append("|---|---|---|---|---|---|\n");
    for (Row row : rows) {
      out.append("| ")
          .append(row.example())
          .append(" | ")
          .append(row.kind())
          .append(" | ")
          .append(row.expected())
          .append(" | ")
          .append(row.actual())
          .append(" | ")
          .append(row.passed() ? "pass" : "**fail**")
          .append(" | ")
          .append(cell(DecisionComparison.describe(row.differences())))
          .append(" |\n");
    }
    return out.toString();
  }

  private static String cell(String text) {
    return text.replace("|", "\\|");
  }

  private static String oneLine(@Nullable String message) {
    String text = message == null ? "failed" : message.strip().replaceAll("\\s+", " ");
    return text.length() > 300 ? text.substring(0, 300) + "…" : text;
  }

  private byte[] read(String folder, String file) {
    try {
      return Files.readAllBytes(dir.resolve(folder).resolve(file));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String query(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  private static String sha256(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
