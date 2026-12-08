package org.openfitnessframework.off.evaluator.db;

import java.util.Objects;

/**
 * Connection settings of the policy store.
 *
 * @param url JDBC URL without credentials, e.g. {@code jdbc:postgresql://db:5432/ova}
 * @param user database role
 * @param password password of the role; never part of {@link #toString()}
 */
public record DatabaseSettings(String url, String user, String password) {

  /** Checks that no setting is missing. */
  public DatabaseSettings {
    Objects.requireNonNull(url, "url");
    Objects.requireNonNull(user, "user");
    Objects.requireNonNull(password, "password");
  }

  @Override
  public String toString() {
    return "DatabaseSettings[url=" + url + ", user=" + user + ", password=***]";
  }
}
