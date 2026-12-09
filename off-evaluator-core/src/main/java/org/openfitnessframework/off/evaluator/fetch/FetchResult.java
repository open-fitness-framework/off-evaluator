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
   * @param errorBody the start of the body of an {@link FetchFailure#HTTP_STATUS} answer, when the
   *     fetcher reads error bodies ({@link FetchLimits#errorBodyBytes()}) and the body fits;
   *     otherwise empty. A copy is returned
   */
  // the body is copied in and out
  @SuppressWarnings("ArrayRecordComponent")
  record Failed(FetchFailure failure, int status, byte[] errorBody) implements FetchResult {
    /** Checks that nothing is missing and copies the body. */
    public Failed {
      Objects.requireNonNull(failure, "failure");
      errorBody = Objects.requireNonNull(errorBody, "errorBody").clone();
    }

    /**
     * A failure without a body.
     *
     * @param failure why
     * @param status the HTTP status, or {@code 0}
     */
    public Failed(FetchFailure failure, int status) {
      this(failure, status, new byte[0]);
    }

    /**
     * A failure without an HTTP status.
     *
     * @param failure why
     */
    public Failed(FetchFailure failure) {
      this(failure, 0);
    }

    @Override
    public byte[] errorBody() {
      return errorBody.clone();
    }

    @Override
    public boolean equals(Object o) {
      return o instanceof Failed other
          && failure == other.failure
          && status == other.status
          && Arrays.equals(errorBody, other.errorBody);
    }

    @Override
    public int hashCode() {
      return Objects.hash(failure, status, Arrays.hashCode(errorBody));
    }

    @Override
    public String toString() {
      // never the content
      return "Failed[failure="
          + failure
          + ", status="
          + status
          + ", errorBody="
          + errorBody.length
          + " bytes]";
    }
  }
}
