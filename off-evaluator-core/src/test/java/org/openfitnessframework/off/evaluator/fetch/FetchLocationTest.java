package org.openfitnessframework.off.evaluator.fetch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

/** PROJ-6, AC-1, AC-9, AC-14, AC-15: configured bases and the locations built from them. */
class FetchLocationTest {

  private static final FetchRules RULES = FetchRules.of(List.of("internal.test"), List.of());
  private static final String HEX = "ab".repeat(32);

  @Test
  void acceptsHttpsBasesWithAPathPrefixAndAllowlistedHttp() {
    FetchLocation base = FetchLocation.base(" https://gateway.example/ofc/ ", RULES);
    assertThat(base.scheme()).isEqualTo("https");
    assertThat(base.host()).isEqualTo("gateway.example");
    assertThat(base.path()).isEqualTo("/ofc/");
    assertThat(FetchLocation.base("http://internal.test:8080/", RULES).toString())
        .isEqualTo("http://internal.test/");
    assertThat(FetchLocation.base("HTTPS://Gateway.Example/", RULES).scheme()).isEqualTo("https");
  }

  @Test
  void refusesBasesThatBreakTheRules() {
    for (String bad :
        List.of(
            "ofc/",
            "ftp://gateway.example/",
            "http://gateway.example/",
            "https://user@gateway.example/",
            "https://gateway.example/ofc",
            "https://gateway.example",
            "https://gateway.example/?a=1",
            "https://gateway.example/?",
            "https://gateway.example/#f",
            "https://gateway.example/a b/",
            "mailto:x@example.org")) {
      assertThatThrownBy(() -> FetchLocation.base(bad, RULES))
          .as(bad)
          .isInstanceOf(IllegalArgumentException.class)
          .message()
          .doesNotContain("gateway.example");
    }
  }

  @Test
  void buildsTheOfcReadinessAddressUnderTheBase() {
    // PROJ-3 AC-8: <OVA_OFC_BASE_URL>readyz, keeping the path prefix
    assertThat(FetchLocation.base("https://gateway.example/ofc/", RULES).readyz().uri().toString())
        .isEqualTo("https://gateway.example/ofc/readyz");
    assertThat(FetchLocation.base("http://internal.test:8080/", RULES).readyz().uri().toString())
        .isEqualTo("http://internal.test:8080/readyz");
  }

  @Test
  void buildsArtifactAddressesUnderTheBase() {
    FetchLocation artifact =
        FetchLocation.base("https://gateway.example/ofc/", RULES).artifact(HEX);
    assertThat(artifact.uri().toString())
        .isEqualTo("https://gateway.example/ofc/artifacts/sha256/" + HEX);
    assertThat(artifact.path()).isEqualTo("/ofc/artifacts/sha256/" + HEX);
    FetchLocation base = FetchLocation.base("https://gateway.example/", RULES);
    for (String bad : List.of("AB".repeat(32), "ab", "zz".repeat(32), "../" + HEX.substring(3))) {
      assertThatThrownBy(() -> base.artifact(bad)).isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void anIdUnderAPrefixIsFetchedWithoutItsFragment() {
    FetchLocation prefix = FetchLocation.base("https://a.example/", RULES);
    FetchLocation id = prefix.under("https://a.example/r.jwt?v=1#x", RULES).orElseThrow();
    assertThat(id.uri().toString()).isEqualTo("https://a.example/r.jwt?v=1");
    // the log form has no query string
    assertThat(id.toString()).isEqualTo("https://a.example/r.jwt");
    assertThat(prefix.under("https://a.example/", RULES).orElseThrow().path()).isEqualTo("/");
  }

  @Test
  void anIdOutsideThePrefixIsNotALocation() {
    FetchLocation prefix = FetchLocation.base("https://a.example/", RULES);
    assertThat(prefix.under("https://a.example.evil/r.jwt", RULES)).isEmpty();
    assertThat(prefix.under("https://A.example/r.jwt", RULES)).isEmpty();
    assertThat(prefix.under("http://a.example/r.jwt", RULES)).isEmpty();
    assertThatThrownBy(() -> prefix.under("https://a.example/a b", RULES))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void anIdThatTheRulesNoLongerAllowIsRefused() {
    FetchLocation prefix = FetchLocation.base("http://internal.test/", RULES);
    assertThatThrownBy(() -> prefix.under("http://internal.test/r", FetchRules.defaults()))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void equalityFollowsTheText() {
    assertThat(FetchLocation.base("https://a.example/", RULES))
        .isEqualTo(FetchLocation.base("https://a.example/", RULES))
        .hasSameHashCodeAs(FetchLocation.base("https://a.example/", RULES))
        .isNotEqualTo(FetchLocation.base("https://b.example/", RULES))
        .isNotEqualTo("https://a.example/");
  }

  // --- PROJ-8: URLs an administrator names, and the OFC issuer directory --------------------

  @Test
  void namedUrlsAreFetchedWithoutTheirFragment() {
    FetchLocation named = FetchLocation.named("https://a.example/jwks?v=1#main", RULES);
    assertThat(named.uri().toString()).isEqualTo("https://a.example/jwks?v=1");
    assertThat(named.toString()).isEqualTo("https://a.example/jwks");
    assertThat(FetchLocation.named("http://internal.test:8080/k", RULES).path()).isEqualTo("/k");
  }

  @Test
  void refusesNamedUrlsThatBreakTheRules() {
    for (String bad : List.of("jwks.json", "urn:x:y", "https://", "https://a b/", "%")) {
      assertThat(FetchLocation.namedProblem(bad, RULES))
          .as(bad)
          .contains(FetchLocation.NamedProblem.NOT_ABSOLUTE);
    }
    for (String bad :
        List.of("ftp://a.example/", "http://a.example/", "https://user@a.example/jwks")) {
      assertThat(FetchLocation.namedProblem(bad, RULES))
          .as(bad)
          .contains(FetchLocation.NamedProblem.NOT_ALLOWED);
    }
    assertThatThrownBy(() -> FetchLocation.named("http://a.example/", RULES))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void asksTheDirectoryWithThePercentEncodedIssuer() {
    FetchLocation base = FetchLocation.base("https://gateway.example/ofc/", RULES);
    FetchLocation entry = base.issuers("https://a.example/i ss/ü?x=1#f~-._");
    assertThat(entry.uri().toString())
        .isEqualTo(
            "https://gateway.example/ofc/v1/issuers?issuer="
                + "https%3A%2F%2Fa.example%2Fi%20ss%2F%C3%BC%3Fx%3D1%23f~-._");
    assertThat(entry.path()).isEqualTo("/ofc/v1/issuers");
    assertThat(entry.toString()).doesNotContain("issuer=");
  }
}
