package dev.emitkit.worker.publish;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.emitkit.vcs.FileContent;
import dev.emitkit.vcs.VcsClient;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PublishPackageLoaderTest {

  private static final String REPO = "acme/api";
  private static final String DIR = ".emitkit/sdk/typescript/";
  private static final String TAG = "sdk/v1.2.3";

  private final VcsClient vcs = mock(VcsClient.class);

  /** Each test loads into its own temp root, so other builds' temp dirs are never counted. */
  @TempDir Path tmp;

  private PublishPackageLoader loader;

  @BeforeEach
  void isolateTempRoot() {
    loader = new PublishPackageLoader(tmp);
  }

  @Test
  void loadsFilesRelativeToThePackageDir_intoRootOfTheTar() throws IOException {
    Map<String, String> files = new LinkedHashMap<>();
    files.put(DIR + "package.json", "{}");
    files.put(DIR + "src/index.ts", "export {};");
    stub(files);

    try (var loaded = loader.load(vcs, REPO, TAG, DIR)) {
      assertThat(entries(loaded.inputTar())).containsExactly("package.json", "src/index.ts");
      assertThat(Files.readString(loaded.dir().resolve("src/index.ts"))).isEqualTo("export {};");
    }
  }

  @Test
  void readsEveryFileAtTheTagRef_neverTheBranch() {
    stub(Map.of(DIR + "package.json", "{}"));

    loader.load(vcs, REPO, TAG, DIR).close();

    verify(vcs).listBlobShas(REPO, TAG, DIR);
    verify(vcs).getFile(REPO, DIR + "package.json", TAG);
    verify(vcs, never()).getFile(anyString(), anyString(), eq("main"));
  }

  @Test
  void closeDeletesTheTempFiles() {
    stub(Map.of(DIR + "package.json", "{}"));
    var loaded = loader.load(vcs, REPO, TAG, DIR);
    Path root = loaded.dir().getParent();

    loaded.close();

    assertThat(root).doesNotExist();
    assertThat(loaded.inputTar()).doesNotExist();
  }

  @Test
  void pathOver100Bytes_roundTripsWithItsFullName() throws IOException {
    String name = "src/" + "a".repeat(120) + ".ts";
    stub(Map.of(DIR + "package.json", "{}", DIR + name, "export {};"));

    try (var loaded = loader.load(vcs, REPO, TAG, DIR)) {
      assertThat(entries(loaded.inputTar())).contains(name);
    }
  }

  @Test
  void overFiveMiB_rejected() {
    String big = "x".repeat(1024 * 1024);
    Map<String, String> files = new LinkedHashMap<>();
    for (int i = 0; i < 6; i++) {
      files.put(DIR + "f" + i + ".txt", big);
    }
    stub(files);

    assertThatThrownBy(() -> loader.load(vcs, REPO, TAG, DIR))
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

    assertThatThrownBy(() -> loader.load(vcs, REPO, TAG, DIR))
        .isInstanceOf(PermanentPublishException.class)
        .hasMessage("package is too large");
  }

  @Test
  void pathEscapingTheDir_rejected_andTempDirRemoved() throws IOException {
    stub(Map.of(DIR + "../../../escape.txt", "x"));
    List<Path> before = publishTempDirs();

    assertThatThrownBy(() -> loader.load(vcs, REPO, TAG, DIR))
        .isInstanceOf(PermanentPublishException.class)
        .hasMessageContaining("leaves the package directory");
    assertThat(publishTempDirs()).containsExactlyInAnyOrderElementsOf(before);
  }

  @Test
  void emptyListing_failsPermanently() {
    stub(Map.of());

    assertThatThrownBy(() -> loader.load(vcs, REPO, TAG, DIR))
        .isInstanceOf(PermanentPublishException.class)
        .hasMessage("no package at " + DIR + " in " + TAG);
  }

  /** Lists the given paths under {@link #DIR} at {@link #TAG} and serves their content. */
  private void stub(Map<String, String> files) {
    Map<String, String> shas = new LinkedHashMap<>();
    for (Map.Entry<String, String> file : files.entrySet()) {
      shas.put(file.getKey(), "sha-" + file.getKey().hashCode());
      when(vcs.getFile(REPO, file.getKey(), TAG))
          .thenReturn(new FileContent(file.getValue(), "sha"));
    }
    when(vcs.listBlobShas(REPO, TAG, DIR)).thenReturn(shas);
  }

  private List<Path> publishTempDirs() throws IOException {
    try (Stream<Path> dirs = Files.list(tmp)) {
      return dirs.filter(p -> p.getFileName().toString().startsWith("publish-"))
          .filter(Files::isDirectory)
          .toList();
    }
  }

  private static List<String> entries(Path tar) throws IOException {
    var names = new java.util.ArrayList<String>();
    try (TarArchiveInputStream in = new TarArchiveInputStream(Files.newInputStream(tar))) {
      for (TarArchiveEntry e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
        names.add(e.getName());
      }
    }
    return names;
  }
}
