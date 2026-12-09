package org.openfitnessframework.off.evaluator.fetch;

import java.util.Arrays;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** The outcome of one fetch. */
public sealed interface FetchResult {

  /**
   * A {@code 2xx} answer within the limits.
   *
   * @param status the HTTP status
   * @param contentType the {@code Content-Type} header, {@code null} if absent
   * @param body the body; a copy is returned
   */
  // the body is copied in and out
  @SuppressWarnings("ArrayRecordComponent")
  record Fetched(int status, @Nullable String contentType, byte[] body) implements FetchResult {
    /** Copies the body. */
    public Fetched {
      body = Objects.requireNonNull(body, "body").clone();
    }

    @Override
    public byte[] body() {
      return body.clone();
    }

    @Override
    public boolean equals(Object o) {
      return o instanceof Fetched other
          && status == other.status
          && Objects.equals(contentType, other.contentType)
          && Arrays.equals(body, other.body);
    }

    @Override
    public int hashCode() {
      return Objects.hash(status, contentType, Arrays.hashCode(body));
    }

    @Override
    public String toString() {
      // never the content
      return "Fetched[status=" + status + ", body=" + body.length + " bytes]";
    }
  }

  /**
   * The fetch failed.
   *
   * @param failure why
   * @param status the HTTP status for {@link FetchFailure#REDIRECT} and {@link
   *     FetchFailure#HTTP_STATUS}, otherwise {@code 0}
   */
  record Failed(FetchFailure failure, int status) implements FetchResult {
    /** Checks that nothing is missing. */
    public Failed {
      Objects.requireNonNull(failure, "failure");
    }

    /**
     * A failure without an HTTP status.
     *
     * @param failure why
     */
    public Failed(FetchFailure failure) {
      this(failure, 0);
    }
  }
}
