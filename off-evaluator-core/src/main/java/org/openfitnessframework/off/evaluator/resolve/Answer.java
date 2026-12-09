package org.openfitnessframework.off.evaluator.resolve;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** What a source answered that did not resolve the artifact (AC-19). */
public sealed interface Answer {

  /**
   * The answer's name in the resolution record.
   *
   * @return {@code not-found}, {@code deleted}, {@code other-bytes}, {@code too-large} or {@code
   *     unavailable}
   */
  String name();

  /** The source does not hold the artifact. */
  record NotFound() implements Answer {
    @Override
    public String name() {
      return "not-found";
    }
  }

  /**
   * The OFC answered {@code 410}.
   *
   * @param deletedAt the RFC 3339 time of the problem body, as sent; {@code null} if missing or
   *     malformed
   * @param reason the reason of the problem body; {@code null} if missing or malformed
   */
  record Deleted(@Nullable String deletedAt, @Nullable String reason) implements Answer {
    /** Both or none. */
    public Deleted {
      if ((deletedAt == null) != (reason == null)) {
        throw new IllegalArgumentException("deletedAt and reason come together");
      }
    }

    @Override
    public String name() {
      return "deleted";
    }
  }

  /** The source answered bytes with another digest. */
  record OtherBytes() implements Answer {
    @Override
    public String name() {
      return "other-bytes";
    }
  }

  /** The source answered more than 16 MiB. */
  record TooLarge() implements Answer {
    @Override
    public String name() {
      return "too-large";
    }
  }

  /**
   * The source could not answer.
   *
   * @param cause {@code status <n>}, {@code timeout}, {@code connection} or {@code refused}
   */
  record Unavailable(String cause) implements Answer {
    /** Checks that nothing is missing. */
    public Unavailable {
      Objects.requireNonNull(cause, "cause");
    }

    @Override
    public String name() {
      return "unavailable";
    }
  }
}
