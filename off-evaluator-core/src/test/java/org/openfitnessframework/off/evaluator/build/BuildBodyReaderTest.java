package org.openfitnessframework.off.evaluator.build;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.core.model.Digest;

/** PROJ-11, AC-3, AC-4, EC-3: the build body. */
class BuildBodyReaderTest {

  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-11-28T12:00:03.700Z"), ZoneOffset.UTC);
  private static final UUID UUID_1 = UUID.fromString("0F8FAD5B-D9CB-469F-A165-70867728950E");
  private static final String SUBJECT =
      "\"subject\":{\"assetId\":\"https://data.example/a\","
          + "\"representationId\":\"https://data.example/a/r\","
          + "\"snapshotId\":\"https://data.example/a/s\",\"digestKind\":\"content\","
          + "\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
          + "a".repeat(64)
          + "\"}}";
  private static final String POLICY = "\"trustPolicy\":{\"id\":\"https://org.example/p\"}";

  private static BuildBodyReader.Read read(String json, boolean withPolicy) {
    return BuildBodyReader.read(
        json.getBytes(StandardCharsets.UTF_8), withPolicy, CLOCK, () -> UUID_1);
  }

  private static List<String> issues(String json) {
    BuildBodyReader.Read read = read(json, true);
    assertThat(read).isInstanceOf(BuildBodyReader.Read.Invalid.class);
    return ((BuildBodyReader.Read.Invalid) read)
        .violations().stream().map(v -> v.pointer() + " " + v.code()).toList();
  }

  @Test
  void fillsInTheDefaults() {
    BuildBodyReader.Read read =
        read("{" + SUBJECT + ",\"purpose\":\"https://p.example/x\"," + POLICY + "}", true);

    BuildBody body = ((BuildBodyReader.Read.Valid) read).body();
    assertThat(body.id()).isEqualTo("urn:uuid:0f8fad5b-d9cb-469f-a165-70867728950e");
    assertThat(body.evaluatedAt()).isEqualTo(Instant.parse("2026-11-28T12:00:03Z"));
    assertThat(body.scope().get("kind").orElseThrow().toString()).contains("whole");
    assertThat(body.assetId()).isEqualTo("https://data.example/a");
    assertThat(body.purpose()).isEqualTo("https://p.example/x");
    assertThat(body.profile()).isNull();
    assertThat(body.trustPolicy()).isEqualTo(new PolicyName("https://org.example/p", null));
  }

  @Test
  void keepsGivenValues() {
    BuildBodyReader.Read read =
        read(
            "{"
                + SUBJECT
                + ",\"profile\":{\"id\":\"https://p.example/1\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
                + "b".repeat(64)
                + "\"}},\"trustPolicy\":{\"id\":\"https://org.example/p\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
                + "c".repeat(64)
                + "\"}},\"scope\":{\"kind\":\"partial\",\"x\":1},\"evaluatedAt\":\"2026-01-01T00:00:00Z\","
                + "\"id\":\"https://e.example/1\"}",
            true);

    BuildBody body = ((BuildBodyReader.Read.Valid) read).body();
    assertThat(body.id()).isEqualTo("https://e.example/1");
    assertThat(body.evaluatedAt()).isEqualTo(Instant.parse("2026-01-01T00:00:00Z"));
    assertThat(java.util.Objects.requireNonNull(body.profile()).id())
        .isEqualTo("https://p.example/1");
    assertThat(java.util.Objects.requireNonNull(body.trustPolicy()).digest())
        .isEqualTo(new Digest("sha-256", "c".repeat(64)));
    assertThat(body.scope().members()).containsKey("x");
  }

  @Test
  void openTrustTakesThePlaceOfTheTrustPolicy() {
    String purpose = ",\"purpose\":\"https://p.example/x\"";
    BuildBodyReader.Read read = read("{" + SUBJECT + purpose + ",\"trust\":\"open\"}", true);

    // PROJ-12, AC-1
    BuildBody body = ((BuildBodyReader.Read.Valid) read).body();
    assertThat(body.openTrust()).isTrue();
    assertThat(body.trustPolicy()).isNull();
    assertThat(issues("{" + SUBJECT + purpose + ",\"trust\":\"open\"," + POLICY + "}"))
        .containsExactly("/trust CONFLICTING_MEMBER");
    assertThat(issues("{" + SUBJECT + purpose + "}"))
        .containsExactly("/trustPolicy MISSING_MEMBER");
    assertThat(issues("{" + SUBJECT + purpose + ",\"trust\":\"closed\"}"))
        .containsExactly("/trust INVALID_VALUE");
    assertThat(issues("{" + SUBJECT + purpose + ",\"trust\":true}"))
        .containsExactly("/trust WRONG_JSON_TYPE");
    // the command line reads neither; --open-trust is an option there
    BuildBodyReader.Read cli = read("{" + SUBJECT + purpose + ",\"trust\":\"open\"}", false);
    assertThat(((BuildBodyReader.Read.Invalid) cli).violations())
        .containsExactly(new BuildViolation("/trust", "UNKNOWN_MEMBER"));
    BuildBody plain =
        ((BuildBodyReader.Read.Valid) read("{" + SUBJECT + purpose + "}", false)).body();
    assertThat(plain.openTrust()).isFalse();
    assertThat(plain.withOpenTrust().openTrust()).isTrue();
  }

  @Test
  void notAnObject() {
    assertThat(read("[1]", true)).isInstanceOf(BuildBodyReader.Read.NotAnObject.class);
    assertThat(read("{", true)).isInstanceOf(BuildBodyReader.Read.NotAnObject.class);
    assertThat(read("{\"a\":1,\"a\":2}", true))
        .isInstanceOf(BuildBodyReader.Read.NotAnObject.class);
    assertThat(BuildBodyReader.object("1".getBytes(StandardCharsets.UTF_8))).isEmpty();
  }

  @Test
  void listsEveryIssue() {
    assertThat(issues("{}"))
        .containsExactly(
            "/subject MISSING_MEMBER", "/profile MISSING_MEMBER", "/trustPolicy MISSING_MEMBER");
    assertThat(
            issues(
                "{\"subject\":1,\"profile\":2,\"purpose\":3,\"trustPolicy\":4,\"scope\":5,"
                    + "\"evaluatedAt\":\"yesterday\",\"id\":\"not a uri\",\"extra/x\":true}"))
        .contains(
            "/extra~1x UNKNOWN_MEMBER",
            "/subject WRONG_JSON_TYPE",
            "/purpose CONFLICTING_MEMBER",
            "/profile WRONG_JSON_TYPE",
            "/purpose WRONG_JSON_TYPE",
            "/trustPolicy WRONG_JSON_TYPE",
            "/scope WRONG_JSON_TYPE",
            "/evaluatedAt INVALID_TIMESTAMP");
    assertThat(issues("{" + SUBJECT + ",\"purpose\":\"relative\"," + POLICY + "}"))
        .containsExactly("/purpose INVALID_URI");
    assertThat(
            issues(
                "{"
                    + SUBJECT
                    + ",\"purpose\":\"https://p.example/x\",\"trustPolicy\":{\"digest\":{\"algorithm\":\"md5\"},\"x\":1}}"))
        .contains("/trustPolicy/x UNKNOWN_MEMBER", "/trustPolicy/id MISSING_MEMBER")
        .anyMatch(i -> i.startsWith("/trustPolicy/digest"));
    assertThat(
            issues(
                "{"
                    + SUBJECT
                    + ",\"purpose\":\"https://p.example/x\",\"trustPolicy\":{\"id\":\"relative\"}}"))
        .anyMatch(i -> i.startsWith("/trustPolicy/id"));
    assertThat(issues("{" + SUBJECT + ",\"profile\":{\"id\":\"x\"}," + POLICY + "}"))
        .anyMatch(i -> i.startsWith("/profile"));
    assertThat(
            issues(
                "{"
                    + SUBJECT
                    + ",\"purpose\":\"https://p.example/x\","
                    + POLICY
                    + ",\"scope\":{}}"))
        .containsExactly("/scope/kind MISSING_MEMBER");
    assertThat(
            issues(
                "{"
                    + SUBJECT
                    + ",\"purpose\":\"https://p.example/x\","
                    + POLICY
                    + ",\"scope\":{\"kind\":1}}"))
        .containsExactly("/scope/kind WRONG_JSON_TYPE");
    assertThat(
            issues(
                "{\"subject\":{\"assetId\":1},\"purpose\":\"https://p.example/x\"," + POLICY + "}"))
        .anyMatch(i -> i.startsWith("/subject"));
  }

  @Test
  void anAssetIdTheOfcCannotSearchOrTheLineCannotCarry() {
    String longId = "https://data.example/" + "x".repeat(2048);
    assertThat(
            issues(
                "{"
                    + SUBJECT.replace("https://data.example/a\"", longId + "\"")
                    + ",\"purpose\":\"https://p.example/x\","
                    + POLICY
                    + "}"))
        .contains("/subject/assetId TOO_LONG");
    assertThat(
            issues(
                "{"
                    + SUBJECT.replace(
                        "https://data.example/a\"", "https://data.example/a\\u2028b\"")
                    + ",\"purpose\":\"https://p.example/x\","
                    + POLICY
                    + "}"))
        .contains("/subject/assetId INVALID_VALUE");
  }

  @Test
  void theCommandLineHasNoTrustPolicy() {
    BuildBodyReader.Read read =
        read("{" + SUBJECT + ",\"purpose\":\"https://p.example/x\"}", false);
    assertThat(((BuildBodyReader.Read.Valid) read).body().trustPolicy()).isNull();
    assertThat(read("{" + SUBJECT + ",\"purpose\":\"https://p.example/x\"," + POLICY + "}", false))
        .isInstanceOf(BuildBodyReader.Read.Invalid.class);
  }

  @Test
  void lineSafety() {
    assertThat(BuildBodyReader.lineSafe("a😀b")).isTrue();
    assertThat(BuildBodyReader.lineSafe("a\uD83Db")).isFalse();
    assertThat(BuildBodyReader.lineSafe("a\uDE00b")).isFalse();
    assertThat(BuildBodyReader.lineSafe("a\u0085b")).isFalse();
    assertThat(BuildBodyReader.lineSafe("a\tb")).isFalse();
  }
}
