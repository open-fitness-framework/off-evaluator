package org.openfitnessframework.off.evaluator.definition;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.ArtifactRef;

class DefinitionFolderTest {

  @TempDir Path folder;

  private static byte[] resource(String name) throws IOException {
    try (InputStream in =
        DefinitionFolderTest.class.getResourceAsStream(
            "/spec-examples/appendix-a/definitions/" + name)) {
      return Objects.requireNonNull(in).readAllBytes();
    }
  }

  @Test
  void readsJsonFilesDirectlyInTheFolder() throws Exception {
    byte[] completeness = resource("attribute-completeness-1.0.json");
    byte[] conformity = resource("schema-conformity-1.0.json");
    Files.write(folder.resolve("b-completeness.json"), completeness);
    Files.write(folder.resolve("a-conformity.json"), conformity);
    Files.writeString(folder.resolve(".hidden.json"), "broken");
    Files.writeString(folder.resolve("notes.txt"), "ignored");
    Files.createDirectory(folder.resolve("sub.json"));
    Files.writeString(folder.resolve("sub.json").resolve("x.json"), "broken");

    SupportedSet set = DefinitionFolder.read(folder);

    assertThat(set.size()).isEqualTo(2);
    assertThat(set.pluginCount()).isEqualTo(1);
    assertThat(set.listed())
        .extracting(l -> l.ref().id() + " " + l.support().apiName())
        .containsExactly(
            AttributeCompletenessPlugin.ID + " plugin",
            "https://defs.example.org/off/schema-conformity/1.0 generic-only");
    assertThat(set.support(AttributeCompletenessPlugin.DEFINITION)).isEqualTo(Support.PLUGIN);
    assertThat(
            set.support(
                new ArtifactRef("https://defs.example/other", Digests.sha256(new byte[] {1}))))
        .isEqualTo(Support.UNSUPPORTED);
  }

  @Test
  void followsSymbolicLinks() throws Exception {
    Path target = Files.createTempFile("definition", ".data");
    try {
      Files.write(target, resource("schema-conformity-1.0.json"));
      Files.createSymbolicLink(folder.resolve("linked.json"), target);
      assertThat(DefinitionFolder.read(folder).size()).isEqualTo(1);
    } finally {
      Files.delete(target);
    }
  }

  @Test
  void theExampleIdWithAnotherDigestIsGenericOnly() throws Exception {
    String changed =
        new String(resource("attribute-completeness-1.0.json"), StandardCharsets.UTF_8)
            .replace("\"version\": \"1.0.0\"", "\"version\": \"1.0.1\"");
    Files.writeString(folder.resolve("changed.json"), changed);

    SupportedSet set = DefinitionFolder.read(folder);

    assertThat(set.listed())
        .singleElement()
        .satisfies(l -> {
          assertThat(l.ref().id()).isEqualTo(AttributeCompletenessPlugin.ID);
          assertThat(l.support()).isEqualTo(Support.GENERIC_ONLY);
        });
    assertThat(set.pluginCount()).isZero();
  }

  @Test
  void anEmptyFolderSupportsNothing() throws Exception {
    assertThat(DefinitionFolder.read(folder).size()).isZero();
    assertThat(SupportedSet.empty().listed()).isEmpty();
  }

  @Test
  void refusesUnusableFolders() {
    assertThatThrownBy(() -> DefinitionFolder.read(folder.resolve("missing")))
        .isInstanceOf(DefinitionFolderException.class)
        .hasMessageContaining("does not exist");
  }

  @Test
  void refusesAnInvalidDefinitionNamingTheFileAndCode() throws Exception {
    Files.writeString(folder.resolve("bad.json"), "{\"secret\":\"content\"}");

    assertThatThrownBy(() -> DefinitionFolder.read(folder))
        .isInstanceOf(DefinitionFolderException.class)
        .hasMessageStartingWith("bad.json: ")
        .hasMessageNotContaining("secret");
  }

  @Test
  void refusesNonJson() throws Exception {
    Files.writeString(folder.resolve("bad.json"), "not json");

    assertThatThrownBy(() -> DefinitionFolder.read(folder)).hasMessageStartingWith("bad.json: ");
  }

  @Test
  void refusesTheSameDefinitionTwice() throws Exception {
    Files.write(folder.resolve("a.json"), resource("schema-conformity-1.0.json"));
    Files.write(folder.resolve("b.json"), resource("schema-conformity-1.0.json"));

    assertThatThrownBy(() -> DefinitionFolder.read(folder)).hasMessage("b.json: DUPLICATE_ENTRY");
  }

  @Test
  void refusesLargeFiles() throws Exception {
    Path big = folder.resolve("big.json");
    try (var out = Files.newOutputStream(big)) {
      out.write(new byte[(int) DefinitionFolder.MAX_FILE_BYTES + 1]);
    }

    assertThatThrownBy(() -> DefinitionFolder.read(folder))
        .hasMessage("big.json: larger than 16 MiB");
  }

  @Test
  void refusesBrokenLinks() throws Exception {
    Files.createSymbolicLink(folder.resolve("dangling.json"), folder.resolve("nowhere"));

    assertThatThrownBy(() -> DefinitionFolder.read(folder))
        .hasMessage("dangling.json: not a regular file");
  }

  @Test
  void refusesUnreadableFiles() throws Exception {
    Path file = folder.resolve("locked.json");
    Files.write(file, resource("schema-conformity-1.0.json"));
    if (!file.toFile().setReadable(false) || Files.isReadable(file)) {
      return; // running as root: permissions do not apply
    }
    assertThatThrownBy(() -> DefinitionFolder.read(folder))
        .hasMessage("locked.json: cannot be read");
  }
}
