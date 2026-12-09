package org.openfitnessframework.off.evaluator.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;

/** PROJ-3 AC-6: the constant names the newest migration shipped in {@code db/migration}. */
class SchemaVersionTest {

  private static final Pattern VERSIONED = Pattern.compile("V([0-9._]+)__.+\\.sql");

  @Test
  void newestIsTheHighestShippedMigration() throws IOException, URISyntaxException {
    URL folder = SchemaVersion.class.getClassLoader().getResource("db/migration");
    assertThat(folder).isNotNull();
    List<MigrationVersion> versions;
    try (Stream<Path> files = Files.list(Path.of(Objects.requireNonNull(folder).toURI()))) {
      versions =
          files
              .map(file -> VERSIONED.matcher(file.getFileName().toString()))
              .filter(Matcher::matches)
              .map(m -> MigrationVersion.fromVersion(m.group(1).replace('_', '.')))
              .sorted(Comparator.naturalOrder())
              .toList();
    }
    assertThat(versions).isNotEmpty();
    assertThat(versions.getLast())
        .as("raise SchemaVersion.NEWEST with every new migration")
        .isEqualTo(MigrationVersion.fromVersion(SchemaVersion.NEWEST));
  }
}
