package io.vanslog.testcontainers.meilisearch;

import org.junit.jupiter.api.Test;
import org.testcontainers.utility.MountableFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SuppressWarnings("resource")
class MeilisearchImportConfigurationTest {

  private enum ImportKind {
    DUMP, SNAPSHOT;

    void addImport(MeilisearchContainer container, MountableFile file) {
      if (this == DUMP) {
        container.withDumpImport(file);
      } else {
        container.withSnapshotImport(file);
      }
    }

    void addFlag(MeilisearchContainer container) {
      if (this == DUMP) {
        container.withIgnoreDumpIfDbExists();
      } else {
        container.withIgnoreSnapshotIfDbExists();
      }
    }

    ImportKind other() {
      return this == DUMP ? SNAPSHOT : DUMP;
    }

    String flag() {
      return this == DUMP ? "--ignore-dump-if-db-exists" : "--ignore-snapshot-if-db-exists";
    }

    String importFlag() {
      return this == DUMP ? "--import-dump" : "--import-snapshot";
    }
  }

  @Test
  void rejectsAnySecondSourceWithoutReplacingTheFirst() {
    MountableFile first = MountableFile.forClasspathResource("meilisearch/fixtures/movies.dump");
    MountableFile second = MountableFile.forClasspathResource("meilisearch/fixtures/movies.snapshot");
    for (ImportKind initial : ImportKind.values()) {
      for (ImportKind next : ImportKind.values()) {
        try (MeilisearchContainer container = new MeilisearchContainer()) {
          initial.addImport(container, first);
          String[] command = container.getCommandParts().clone();
          assertThatThrownBy(() -> next.addImport(container, second))
              .isInstanceOf(IllegalStateException.class);
          assertThat(container.getCopyToFileContainerPathMap()).containsOnlyKeys(first);
          assertThat(container.getCommandParts()).containsExactly(command);
        }
      }
    }
  }

  @Test
  void acceptsMatchingFlagBeforeOrAfterImport() {
    MountableFile file = MountableFile.forClasspathResource("meilisearch/fixtures/movies.dump");
    for (ImportKind kind : ImportKind.values()) {
      for (boolean flagFirst : new boolean[] {true, false}) {
        try (MeilisearchContainer container = new MeilisearchContainer()) {
          if (flagFirst) {
            kind.addFlag(container);
          }
          kind.addImport(container, file);
          if (!flagFirst) {
            kind.addFlag(container);
          }
          assertThat(container.getCommandParts()).contains(kind.importFlag(), kind.flag());
          assertThat(container.getCopyToFileContainerPathMap()).containsOnlyKeys(file);
        }
      }
    }
  }

  @Test
  void rejectsMismatchedFlagsInBothOrdersWithoutChangingTheImport() {
    MountableFile file = MountableFile.forClasspathResource("meilisearch/fixtures/movies.dump");
    for (ImportKind kind : ImportKind.values()) {
      try (MeilisearchContainer container = new MeilisearchContainer()) {
        kind.addFlag(container);
        assertThatThrownBy(() -> kind.other().addImport(container, file))
            .isInstanceOf(IllegalStateException.class);
        assertThat(container.getCopyToFileContainerPathMap()).isEmpty();
        kind.addImport(container, file);
        assertThat(container.getCommandParts()).contains(kind.importFlag(), kind.flag());
      }
      try (MeilisearchContainer container = new MeilisearchContainer()) {
        kind.addImport(container, file);
        String[] command = container.getCommandParts().clone();
        assertThatThrownBy(() -> kind.other().addFlag(container))
            .isInstanceOf(IllegalStateException.class);
        assertThat(container.getCommandParts()).containsExactly(command);
        assertThat(container.getCopyToFileContainerPathMap()).containsOnlyKeys(file);
      }
    }
  }
}
