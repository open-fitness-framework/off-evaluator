package org.openfitnessframework.off.evaluator.server.cli;

import java.net.ConnectException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.channels.UnresolvedAddressException;
import java.time.Duration;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.net.ssl.SSLException;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/**
 * Sends one call to the OVA's API (PROJ-15, AC-15 to AC-17): the given bytes unchanged as {@code
 * application/json} with the bearer token, at most 10 seconds to connect and 60 seconds for the
 * whole call, no redirect followed. Sorts the answer into the API's answer, a problem, or "could
 * not be reached". No text it returns holds the token, a query string or an exception message.
 */
final class ApiClient {

  static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
  static final Duration CALL_TIMEOUT = Duration.ofSeconds(60);

  private static final String APPLICATION_JSON = "application/json";
  private static final String PROBLEM_JSON = "application/problem+json";

  private final ApiOptions.Connection connection;
  private final Duration connectTimeout;
  private final Duration callTimeout;

  ApiClient(ApiOptions.Connection connection) {
    this(connection, CONNECT_TIMEOUT, CALL_TIMEOUT);
  }

  ApiClient(ApiOptions.Connection connection, Duration connectTimeout, Duration callTimeout) {
    this.connection = Objects.requireNonNull(connection, "connection");
    this.connectTimeout = Objects.requireNonNull(connectTimeout, "connectTimeout");
    this.callTimeout = Objects.requireNonNull(callTimeout, "callTimeout");
  }

  /** What came back. */
  sealed interface Reply {}

  /**
   * The API's answer: a {@code 2xx} status with a JSON body.
   *
   * @param status the status
   * @param json the body
   */
  record Answer(int status, JsonNode json) implements Reply {}

  /**
   * A problem: a {@code 4xx} or {@code 5xx} status with an {@code application/problem+json} object.
   *
   * @param status the status
   * @param json the problem
   * @param retryAfter the {@code Retry-After} header, if any
   */
  record Problem(int status, JsonNode json, @Nullable String retryAfter) implements Reply {}

  /**
   * The OVA could not be reached, or did not answer like the API.
   *
   * @param message what happened, naming the base URL; never the token
   */
  record Unreachable(String message) implements Reply {}

  /**
   * Posts bytes.
   *
   * @param path the path below the base URL, e.g. {@code v1/policies}
   * @param body the body, sent unchanged
   * @return the reply
   */
  Reply post(String path, byte[] body) {
    URI uri = connection.base().resolve(path);
    HttpClient.Builder builder =
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(connectTimeout)
            .followRedirects(HttpClient.Redirect.NEVER);
    if (connection.ssl() != null) {
      builder.sslContext(Objects.requireNonNull(connection.ssl()));
    }
    HttpRequest request =
        HttpRequest.newBuilder(uri)
            .timeout(callTimeout)
            .header("Content-Type", APPLICATION_JSON)
            .header("Accept", APPLICATION_JSON + ", " + PROBLEM_JSON)
            .header("Authorization", "Bearer " + connection.token())
            .POST(HttpRequest.BodyPublishers.ofByteArray(body))
            .build();
    HttpClient client = builder.build();
    CompletableFuture<HttpResponse<byte[]>> call =
        client.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
    try {
      return sort(call.get(callTimeout.toMillis(), TimeUnit.MILLISECONDS));
    } catch (TimeoutException e) {
      call.cancel(true);
      return unreachable("the call took longer than " + callTimeout.toSeconds() + " seconds");
    } catch (ExecutionException e) {
      return unreachable(cause(e.getCause()));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      call.cancel(true);
      return unreachable("the call was interrupted");
    } finally {
      client.shutdownNow();
    }
  }

  private Reply sort(HttpResponse<byte[]> response) {
    int status = response.statusCode();
    if (status >= 300 && status < 400) {
      return notTheApi("it answered with a redirect (" + status + "), which is not followed");
    }
    String type =
        response
            .headers()
            .firstValue("Content-Type")
            .map(t -> t.split(";", 2)[0].trim().toLowerCase(Locale.ROOT))
            .orElse("");
    JsonNode json = CliJson.parse(response.body());
    if (status >= 400 && status < 600) {
      if (type.equals(PROBLEM_JSON) && json != null && json.isObject()) {
        return new Problem(status, json, response.headers().firstValue("Retry-After").orElse(null));
      }
      return notTheApi("it answered " + status + " without the API's problem details");
    }
    if (status >= 200 && status < 300 && type.equals(APPLICATION_JSON) && json != null) {
      return new Answer(status, json);
    }
    return notTheApi("it answered " + status + " with something that is not the API's answer");
  }

  private Unreachable notTheApi(String what) {
    return new Unreachable(notTheApi(connection.base(), what));
  }

  /** The text for an answer that is not the API's. */
  static String notTheApi(URI base, String what) {
    return "the OVA at " + base + " did not answer as the API: " + what;
  }

  private Unreachable unreachable(String what) {
    return new Unreachable("the OVA could not be reached at " + connection.base() + ": " + what);
  }

  private String cause(@Nullable Throwable failure) {
    for (Throwable t = failure; t != null; t = t.getCause()) {
      if (t instanceof HttpConnectTimeoutException) {
        return "connecting took longer than " + connectTimeout.toSeconds() + " seconds";
      }
      if (t instanceof HttpTimeoutException) {
        return "the call took longer than " + callTimeout.toSeconds() + " seconds";
      }
      if (t instanceof UnresolvedAddressException || t instanceof UnknownHostException) {
        return "the host name could not be resolved";
      }
      if (t instanceof SSLException) {
        return "the TLS connection failed (check the certificate, or pass --ca-file)";
      }
    }
    for (Throwable t = failure; t != null; t = t.getCause()) {
      if (t instanceof ConnectException) {
        return "the connection was refused";
      }
    }
    return "the connection failed";
  }
}
