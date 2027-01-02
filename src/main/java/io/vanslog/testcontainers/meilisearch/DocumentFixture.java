package io.vanslog.testcontainers.meilisearch;

import java.util.Objects;

record DocumentFixture(String indexUid, String primaryKey, String resource) {
  DocumentFixture {
    Objects.requireNonNull(indexUid, "indexUid");
    Objects.requireNonNull(primaryKey, "primaryKey");
    Objects.requireNonNull(resource, "classpathResource");
  }
}
