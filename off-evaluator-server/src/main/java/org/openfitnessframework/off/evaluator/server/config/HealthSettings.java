package org.openfitnessframework.off.evaluator.server.config;

import java.util.Arrays;
import java.util.Objects;

/**
 * Settings of {@code /health}.
 *
 * @param token the health token, empty if none is usable (then {@code /health} always answers 401);
 *     a copy is returned
 * @param version the image's {@code APP_VERSION}
 * @param commit the image's {@code GIT_COMMIT}
 */
// the token is copied in and out
@SuppressWarnings("ArrayRecordComponent")
public record HealthSettings(byte[] token, String version, String commit) {

  /** Copies the token. */
  public HealthSettings {
    token = Objects.requireNonNull(token, "token").clone();
    Objects.requireNonNull(version, "version");
    Objects.requireNonNull(commit, "commit");
  }

  @Override
  public byte[] token() {
    return token.clone();
  }

  @Override
  public boolean equals(Object o) {
    return o instanceof HealthSettings other
        && Arrays.equals(token, other.token)
        && version.equals(other.version)
        && commit.equals(other.commit);
  }

  @Override
  public int hashCode() {
    return Objects.hash(Arrays.hashCode(token), version, commit);
  }

  @Override
  public String toString() {
    // never the token
    return "HealthSettings[token="
        + (token.length == 0 ? "none" : "set")
        + ", version="
        + version
        + ", commit="
        + commit
        + "]";
  }
}
