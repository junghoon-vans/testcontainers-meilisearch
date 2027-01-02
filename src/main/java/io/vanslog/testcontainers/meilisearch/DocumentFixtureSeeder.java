package io.vanslog.testcontainers.meilisearch;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Internal, bounded REST client for startup fixture indexing. */
final class DocumentFixtureSeeder {
  private static final JsonFactory JSON = new JsonFactory();
  private final String endpoint;
  private final String key;
  private final Duration timeout;
  private final Duration interval;
  private final HttpClient client;

  DocumentFixtureSeeder(String endpoint, String key) {
    this(endpoint, key, Duration.ofSeconds(60), Duration.ofMillis(100));
  }

  DocumentFixtureSeeder(String endpoint, String key, Duration timeout, Duration interval) {
    this.endpoint = endpoint;
    this.key = key;
    this.timeout = timeout;
    this.interval = interval;
    this.client = HttpClient.newBuilder().connectTimeout(timeout).build();
  }

  void seed(DocumentFixture fixture) {
    Long task = null;
    long deadline = System.nanoTime() + timeout.toNanos();
    try {
      byte[] documents = readFixture(fixture);
      String path = "/indexes/" + encode(fixture.indexUid()) + "/documents?primaryKey=" + encode(fixture.primaryKey());
      String response = send(path, documents, deadline);
      try (JsonParser parser = JSON.createParser(response)) {
        if (parser.nextToken() != JsonToken.START_OBJECT) throw new IOException("invalid task response");
        while (parser.nextToken() != JsonToken.END_OBJECT) {
          String field = parser.currentName();
          JsonToken value = parser.nextToken();
          if ("taskUid".equals(field) && value == JsonToken.VALUE_NUMBER_INT) task = parser.getLongValue();
          else parser.skipChildren();
        }
      }
      if (task == null || task < 0) throw new IOException("missing task UID");
      while (true) {
        String status = null;
        response = send("/tasks/" + task, null, deadline);
        try (JsonParser parser = JSON.createParser(response)) {
          if (parser.nextToken() != JsonToken.START_OBJECT) throw new IOException("invalid task response");
          while (parser.nextToken() != JsonToken.END_OBJECT) {
            String field = parser.currentName();
            JsonToken value = parser.nextToken();
            if ("status".equals(field) && value == JsonToken.VALUE_STRING) status = parser.getText();
            else parser.skipChildren();
          }
        }
        if ("succeeded".equals(status)) return;
        if ("failed".equals(status) || "canceled".equals(status)) {
          throw failure(fixture, task, "task " + status);
        }
        if (!"enqueued".equals(status) && !"processing".equals(status)) throw new IOException("invalid task status");
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) throw new HttpTimeoutException("timeout");
        TimeUnit.NANOSECONDS.sleep(Math.min(interval.toNanos(), remaining));
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw failure(fixture, task, "interrupted");
    } catch (IOException | IllegalArgumentException e) {
      throw failure(fixture, task, e instanceof HttpTimeoutException ? "timeout" : "invalid fixture or indexing request failed");
    }
  }

  private byte[] readFixture(DocumentFixture fixture) throws IOException {
    ClassLoader loader = Thread.currentThread().getContextClassLoader();
    if (loader == null) loader = DocumentFixtureSeeder.class.getClassLoader();
    try (InputStream input = loader.getResourceAsStream(fixture.resource())) {
      if (input == null) throw new IOException("missing resource");
      byte[] data = input.readAllBytes();
      try (JsonParser parser = JSON.createParser(data)) {
        if (parser.nextToken() != JsonToken.START_ARRAY) throw new IOException("expected array");
        JsonToken token;
        while ((token = parser.nextToken()) != JsonToken.END_ARRAY) {
          if (token != JsonToken.START_OBJECT) throw new IOException("expected object");
          parser.skipChildren();
        }
        if (parser.nextToken() != null) throw new IOException("trailing data");
      }
      return data;
    }
  }

  private String send(String path, byte[] body, long deadline) throws IOException, InterruptedException {
    long remaining = deadline - System.nanoTime();
    if (remaining <= 0) throw new HttpTimeoutException("timeout");
    HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(endpoint + path)).timeout(Duration.ofNanos(remaining));
    if (key != null && !key.isEmpty()) request.header("Authorization", "Bearer " + key);
    if (body == null) request.GET();
    else request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofByteArray(body));

    // Bound consumption of the response body as well as the wait for headers.
    var pending = client.sendAsync(request.build(), HttpResponse.BodyHandlers.ofString());
    try {
      HttpResponse<String> response = pending.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
      if (response.statusCode() < 200 || response.statusCode() >= 300) throw new IOException("HTTP request failed");
      return response.body();
    } catch (TimeoutException e) {
      pending.cancel(true);
      throw new HttpTimeoutException("timeout");
    } catch (InterruptedException e) {
      pending.cancel(true);
      throw e;
    } catch (ExecutionException e) {
      if (e.getCause() instanceof IOException cause) throw cause;
      throw new IOException("HTTP request failed", e);
    }
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
  }

  private static IllegalStateException failure(DocumentFixture fixture, Long task, String reason) {
    return new IllegalStateException("Document fixture '" + fixture.resource() + "' for index '" + fixture.indexUid()
        + "'" + (task == null ? "" : " task " + task) + ": " + reason);
  }
}
