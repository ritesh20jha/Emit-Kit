package dev.emitkit.worker.publish;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.emitkit.vcs.FileContent;
import dev.emitkit.vcs.VcsClient;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.junit.jupiter.api.Test;

class PublishPackageLoaderTest {

  private static final String DIR = ".emitkit/sdk/typescript/";
  private static final String TAG = "sdk/v1.2.3";

  private final VcsClient vcs = mock(VcsClient.class);
  private final PublishPackageLoader loader = new PublishPackageLoader();

  @Test
  void loadsFilesRelativeToThePackageDir_intoRootOfTheTar() throws IOException {
    Map<String, String> files = new LinkedHashMap<>();
    files.put(DIR + "package.json", "{}");
    files.put(DIR + "src/index.ts", "export {};");
    stub(files);

    try (var loaded = loader.load(vcs, "acme/api", TAG, DIR)) {
      assertThat(entries(loaded.inputTar())).containsExactly("package.json", "src/index.ts");
      assertThat(Files.readString(loaded.dir().resolve("src/index.ts"))).isEqualTo("export {};");
    }
  }

  @Test
  void closeDeletesTheTempFiles() {
    stub(Map.of(DIR + "package.json", "{}"));
    var loaded = loader.load(vcs, "acme/api", TAG, DIR);
    Path root = loaded.dir().getParent();

    loaded.close();

    assertThat(root).doesNotExist();
    assertThat(loaded.inputTar()).doesNotExist();
  }

  @Test
  void overFiveMiB_rejected() {
    String big = "x".repeat(1024 * 1024);
    Map<String, String> files = new LinkedHashMap<>();
    for (int i = 0; i < 6; i++) {
      files.put(DIR + "f" + i + ".txt", big);
    }
    stub(files);

    assertThatThrownBy(() -> loader.load(vcs, "acme/api", TAG, DIR))
        .isInstanceOf(PermanentPublishException.class)
        .hasMessage("package is too large");
  }

  @Test
  void overTwoThousandFiles_rejected() {
    Map<String, String> files = new LinkedHashMap<>();
    for (int i = 0; i <= 2000; i++) {
      files.put(DIR + "f" + i + ".txt", "");
    }
    stub(files);

    assertThatThrownBy(() -> loader.load(vcs, "acme/api", TAG, DIR))
        .isInstanceOf(PermanentPublishException.class)
        .hasMessage("package is too large");
  }

  @Test
  void pathEscapingTheDir_rejected() {
    stub(Map.of(DIR + "../../../escape.txt", "x"));

    assertThatThrownBy(() -> loader.load(vcs, "acme/api", TAG, DIR))
        .isInstanceOf(PermanentPublishException.class)
        .hasMessageContaining("leaves the package directory");
  }

  @Test
  void emptyListing_failsPermanently() {
    stub(Map.of());

    assertThatThrownBy(() -> loader.load(vcs, "acme/api", TAG, DIR))
        .isInstanceOf(PermanentPublishException.class)
        .hasMessage("no package at " + DIR + " in " + TAG);
  }

  /** Lists the given paths under {@link #DIR} and serves their content. */
  private void stub(Map<String, String> files) {
    Map<String, String> shas = new LinkedHashMap<>();
    files.forEach((path, content) -> shas.put(path, "sha-" + path.hashCode()));
    when(vcs.listBlobShas(anyString(), anyString(), anyString())).thenReturn(shas);
    when(vcs.getFile(anyString(), anyString(), anyString()))
        .thenAnswer(inv -> new FileContent(files.get(inv.getArgument(1, String.class)), "sha"));
  }

  private static java.util.List<String> entries(Path tar) throws IOException {
    var names = new java.util.ArrayList<String>();
    try (TarArchiveInputStream in = new TarArchiveInputStream(Files.newInputStream(tar))) {
      for (TarArchiveEntry e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
        names.add(e.getName());
      }
    }
    return names;
  }
}
