package org.openfitnessframework.off.evaluator.server.http;

import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.evaluator.server.config.HealthSettings;
import org.openfitnessframework.off.evaluator.server.health.ComponentReport;
import org.openfitnessframework.off.evaluator.server.health.HealthReport;
import tools.jackson.databind.node.ObjectNode;

/**
 * The probes (PROJ-3): {@code /livez} (the process runs), {@code /readyz} (the critical components
 * are up; no details) and {@code /health} (every configured component, only with the health token).
 * Every answer is {@code no-store}; nothing in an answer names the token or a credential.
 */
public final class HealthApi {

  private static final String BEARER = "bearer ";

  private final ReadinessCheck readiness;
  private final Supplier<HealthReport> report;
  private final HealthSettings settings;

  /** SHA-256 of the health token; empty if there is none. */
  private final byte[] token;

  private final Responses responses;

  /**
   * Creates the probes.
   *
   * @param readiness behind {@code /readyz}: the critical components
   * @param report behind {@code /health}: every configured component
   * @param settings token, version and commit
   * @param catalogue the problem catalogue
   */
  public HealthApi(
      ReadinessCheck readiness,
      Supplier<HealthReport> report,
      HealthSettings settings,
      ProblemCatalogue catalogue) {
    this.readiness = Objects.requireNonNull(readiness, "readiness");
    this.report = Objects.requireNonNull(report, "report");
    this.settings = Objects.requireNonNull(settings, "settings");
    byte[] configured = settings.token();
    this.token = configured.length == 0 ? configured : sha256(configured);
    this.responses = new Responses(catalogue);
  }

  /**
   * Only {@code /livez} and {@code /readyz}; {@code /health} always answers 401.
   *
   * @param readiness behind {@code /readyz}
   * @param catalogue the problem catalogue
   * @return the probes
   */
  static HealthApi readinessOnly(ReadinessCheck readiness, ProblemCatalogue catalogue) {
    // without a token the report is never asked for
    return new HealthApi(
        readiness,
        () -> new HealthReport(List.of()),
        new HealthSettings(new byte[0], "unknown", "unknown"),
        catalogue);
  }

  void register(RoutesConfig routes) {
    routes.get("/livez", ctx -> probe(ctx, true));
    routes.get("/readyz", ctx -> probe(ctx, readiness.isReady()));
    routes.get("/health", this::health);
  }

  private static void probe(Context ctx, boolean up) {
    ctx.header("Cache-Control", "no-store")
        .status(up ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE)
        .contentType(OvaServer.JSON)
        .result(up ? OvaServer.UP : OvaServer.DOWN);
  }

  private void health(Context ctx) {
    ctx.header("Cache-Control", "no-store");
    if (!authorised(ctx.header("Authorization"))) {
      ctx.header("WWW-Authenticate", "Bearer");
      responses.problem(ctx, ProblemCode.HEALTH_TOKEN_REFUSED);
      return;
    }
    HealthReport current = report.get();
    HealthReport.Status status = current.status();
    ObjectNode body = Responses.JSON.createObjectNode();
    body.put("status", status.value());
    body.put("version", settings.version());
    body.put("commit", settings.commit());
    ObjectNode checks = body.putObject("checks");
    for (ComponentReport component : current.components()) {
      ObjectNode check = checks.putObject(component.name());
      check.put("status", component.up() ? "up" : "down");
      check.put("critical", component.critical());
      String error = component.error();
      if (component.up() || error == null) {
        check.put("latencyMs", component.latencyMs());
      } else {
        check.put("error", error);
      }
    }
    Responses.json(ctx, status == HealthReport.Status.DOWN ? 503 : 200, body);
  }

  /** Constant-time comparison with the token; any other form of the header is refused. */
  private boolean authorised(@Nullable String header) {
    if (token.length == 0 || header == null || header.length() <= BEARER.length()) {
      return false;
    }
    if (!header.substring(0, BEARER.length()).toLowerCase(Locale.ROOT).equals(BEARER)) {
      return false;
    }
    byte[] presented = header.substring(BEARER.length()).getBytes(StandardCharsets.UTF_8);
    // digests of equal length: the comparison reveals neither content nor length
    return MessageDigest.isEqual(sha256(presented), token);
  }

  private static byte[] sha256(byte[] bytes) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(bytes);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is part of every JDK", e);
    }
  }
}
