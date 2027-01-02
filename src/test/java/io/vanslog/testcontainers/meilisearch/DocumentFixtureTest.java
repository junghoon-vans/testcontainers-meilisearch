package io.vanslog.testcontainers.meilisearch;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.testcontainers.utility.MountableFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SuppressWarnings("resource")
class DocumentFixtureTest {
  private static final String FIRST = "document-fixtures/first.json";
  private static final String SECOND = "document-fixtures/second.json";
  private static final String DUMP = "meilisearch/fixtures/movies.dump";
  private static final String SNAPSHOT = "meilisearch/fixtures/movies.snapshot";

  @Test
  void immediatelySearchesWithoutAuthenticationAndPreservesOrder() throws Exception {
    try (MeilisearchContainer container = new MeilisearchContainer()
        .withDocuments("movies", "id", FIRST).withDocuments("movies", "id", SECOND)) {
      container.start();
      assertThat(search(container, null)).contains("second").doesNotContain("first");
    }
  }

  @Test
  void immediatelySearchesWithAuthentication() throws Exception {
    try (MeilisearchContainer container = new MeilisearchContainer().withMasterKey("a-master-key-with-16-bytes")
        .withDocuments("movies", "id", FIRST)) {
      container.start();
      assertThat(search(container, "a-master-key-with-16-bytes")).contains("first");
    }
  }

  @Test
  void failedIndexingTaskFailsStartup() {
    try (MeilisearchContainer container = new MeilisearchContainer()
        .withDocuments("movies", "id", "document-fixtures/failed.json")) {
      assertThatThrownBy(container::start).hasStackTraceContaining("document-fixtures/failed.json")
          .hasStackTraceContaining("movies").hasStackTraceContaining("task 0").hasStackTraceContaining("failed");
    }
  }

  @Test
  void rejectsImportsInBothOrdersAndOverloads() {
    MountableFile dump = MountableFile.forClasspathResource(DUMP);
    MountableFile snapshot = MountableFile.forClasspathResource(SNAPSHOT);
    assertThatThrownBy(() -> new MeilisearchContainer().withDocuments("x", "id", FIRST).withDumpImport(DUMP)).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> new MeilisearchContainer().withDocuments("x", "id", FIRST).withDumpImport(dump)).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> new MeilisearchContainer().withDocuments("x", "id", FIRST).withSnapshotImport(SNAPSHOT)).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> new MeilisearchContainer().withDocuments("x", "id", FIRST).withSnapshotImport(snapshot)).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> new MeilisearchContainer().withDumpImport(DUMP).withDocuments("x", "id", FIRST)).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> new MeilisearchContainer().withSnapshotImport(SNAPSHOT).withDocuments("x", "id", FIRST)).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void rejectsMissingMalformedAndNonObjectFixtures() {
    DocumentFixtureSeeder seeder = new DocumentFixtureSeeder("http://localhost:1", null, Duration.ofSeconds(1), Duration.ofMillis(1));
    for (String resource : new String[] {"missing.json", "document-fixtures/invalid.json", "document-fixtures/not-objects.json"}) {
      assertThatThrownBy(() -> seeder.seed(new DocumentFixture("movies", "id", resource)))
          .isInstanceOf(IllegalStateException.class).hasMessageContaining(resource).hasMessageContaining("movies");
    }
  }

  @Test
  void missingAndMalformedFixturesFailStartup() {
    for (String resource : new String[] {"missing.json", "document-fixtures/invalid.json"}) {
      try (MeilisearchContainer container = new MeilisearchContainer().withDocuments("movies", "id", resource)) {
        assertThatThrownBy(container::start).hasStackTraceContaining(resource).hasStackTraceContaining("movies");
      }
    }
  }

  @Test
  void rejectsCanceledTaskAndBoundsPolling() throws Exception {
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/indexes", exchange -> {
      byte[] response = "{\"taskUid\":42}".getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(202, response.length);
      exchange.getResponseBody().write(response);
      exchange.close();
    });
    server.createContext("/tasks/42", exchange -> {
      String status = exchange.getRequestHeaders().containsKey("Authorization") ? "canceled" : "processing";
      byte[] response = ("{\"status\":\"" + status + "\"}").getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(200, response.length);
      exchange.getResponseBody().write(response);
      exchange.close();
    });
    server.start();
    try {
      String endpoint = "http://127.0.0.1:" + server.getAddress().getPort();
      DocumentFixture fixture = new DocumentFixture("movies", "id", FIRST);
      assertThatThrownBy(() -> new DocumentFixtureSeeder(endpoint, "secret-key", Duration.ofSeconds(2), Duration.ofMillis(5)).seed(fixture))
          .hasMessageContaining("canceled").hasMessageContaining("task 42").hasMessageNotContaining("secret-key");
      assertThatThrownBy(() -> new DocumentFixtureSeeder(endpoint, null, Duration.ofMillis(250), Duration.ofMillis(5)).seed(fixture))
          .hasMessageContaining("task 42").hasMessageContaining("timeout");
    } finally {
      server.stop(0);
    }
  }

  @Test
  void timesOutAnUnresponsiveRequest() throws Exception {
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/indexes", exchange -> {
      try {
        Thread.sleep(500);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      } finally {
        exchange.close();
      }
    });
    server.start();
    try {
      String endpoint = "http://127.0.0.1:" + server.getAddress().getPort();
      assertThatThrownBy(() -> new DocumentFixtureSeeder(endpoint, null, Duration.ofMillis(150), Duration.ofMillis(5))
          .seed(new DocumentFixture("movies", "id", FIRST)))
          .hasMessageContaining(FIRST).hasMessageContaining("movies").hasMessageContaining("timeout");
    } finally {
      server.stop(0);
    }
  }

  @Test
  void timesOutWhenTaskResponseBodyNeverCompletes() throws Exception {
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    CountDownLatch releaseBody = new CountDownLatch(1);
    server.createContext("/indexes", exchange -> {
      byte[] response = "{\"taskUid\":42}".getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(202, response.length);
      exchange.getResponseBody().write(response);
      exchange.close();
    });
    server.createContext("/tasks/42", exchange -> {
      try {
        exchange.sendResponseHeaders(200, 0);
        exchange.getResponseBody().write('{');
        exchange.getResponseBody().flush();
        releaseBody.await(10, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      } finally {
        exchange.close();
      }
    });
    server.start();
    try {
      String endpoint = "http://127.0.0.1:" + server.getAddress().getPort();
      assertThatThrownBy(() -> new DocumentFixtureSeeder(endpoint, null, Duration.ofSeconds(1), Duration.ofMillis(5))
          .seed(new DocumentFixture("movies", "id", FIRST)))
          .hasMessageContaining(FIRST).hasMessageContaining("task 42").hasMessageContaining("timeout");
    } finally {
      releaseBody.countDown();
      server.stop(0);
    }
  }

  @Test
  void rejectsFixtureSeedingOnReusableContainers() {
    try (MeilisearchContainer container = new MeilisearchContainer().withReuse(true).withDocuments("movies", "id", FIRST)) {
      assertThatThrownBy(container::configure).hasMessageContaining("reusable");
    }
  }

  private static String search(MeilisearchContainer container, String key) throws Exception {
    HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(container.getEndpoint() + "/indexes/movies/search?q="));
    if (key != null) request.header("Authorization", "Bearer " + key);
    HttpResponse<String> response = HttpClient.newHttpClient().send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
    assertThat(response.statusCode()).isEqualTo(200);
    return response.body();
  }
}
