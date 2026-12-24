package dev.emitkit.worker.publish;

import dev.emitkit.vcs.VcsClient;
import dev.emitkit.vcs.error.VcsNotFoundException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Reads one package from a release tag and packs it for the publish sandbox. Files are small text,
 * so each one is read whole, and the package is capped in count and in bytes.
 */
@Component
@ConditionalOnProperty(prefix = "emitkit.publish.sandbox", name = "enabled", havingValue = "true")
class PublishPackageLoader {

  private static final Logger LOG = LoggerFactory.getLogger(PublishPackageLoader.class);
  static final int MAX_FILES = 2000;
  static final long MAX_BYTES = 5L << 20;
  private static final String PACKAGE_DIR = "package";
  private static final String INPUT_TAR = "in.tar";
  private static final int CREDENTIAL_MODE = 0600;

  /**
   * The unpacked package and its tar, both in one temp directory. {@link #close} deletes them.
   *
   * @param root the temp directory
   */
  record Loaded(Path root) implements AutoCloseable {

    /** The unpacked package files. */
    Path dir() {
      return root.resolve(PACKAGE_DIR);
    }

    /** The package as a tar with {@code package.json} at its root. */
    Path inputTar() {
      return root.resolve(INPUT_TAR);
    }

    @Override
    public void close() {
      deleteTree(root);
    }
  }

  /**
   * Loads the files under {@code packageDir} at {@code tag}. The caller closes the result.
   *
   * @throws PermanentPublishException if the package is empty, too large or has a path outside its
   *     directory
   * @throws VcsNotFoundException if the tag does not exist
   */
  Loaded load(VcsClient vcs, String repo, String tag, String packageDir) {
    Map<String, String> shas = vcs.listBlobShas(repo, tag, packageDir);
    if (shas.isEmpty()) {
      throw new PermanentPublishException("no package at " + packageDir + " in " + tag);
    }
    if (shas.size() > MAX_FILES) {
      throw new PermanentPublishException("package is too large");
    }
    Loaded loaded = null;
    try {
      loaded = new Loaded(Files.createTempDirectory("publish-"));
      pack(vcs, repo, tag, packageDir, shas.keySet(), loaded);
      return loaded;
    } catch (IOException e) {
      discard(loaded);
      throw new UncheckedIOException("the package could not be written to a temp dir", e);
    } catch (RuntimeException e) {
      discard(loaded);
      throw e;
    }
  }

  /** Packs the registry config files into a tar, each entry readable by its owner only. */
  static byte[] credentialsTar(Map<String, byte[]> files) {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (TarArchiveOutputStream tar = new TarArchiveOutputStream(bytes)) {
      for (Map.Entry<String, byte[]> file : new TreeMap<>(files).entrySet()) {
        TarArchiveEntry entry = new TarArchiveEntry(file.getKey());
        entry.setMode(CREDENTIAL_MODE);
        entry.setSize(file.getValue().length);
        tar.putArchiveEntry(entry);
        tar.write(file.getValue());
        tar.closeArchiveEntry();
      }
    } catch (IOException e) {
      throw new UncheckedIOException("the credentials could not be packed", e);
    }
    return bytes.toByteArray();
  }

  private static void pack(
      VcsClient vcs, String repo, String tag, String packageDir, Set<String> paths, Loaded loaded)
      throws IOException {
    Path dir = loaded.dir().normalize();
    Files.createDirectories(dir);
    long total = 0;
    try (TarArchiveOutputStream tar =
        new TarArchiveOutputStream(Files.newOutputStream(loaded.inputTar()))) {
      for (String path : paths) {
        Path target = inside(dir, path, packageDir);
        byte[] bytes = vcs.getFile(repo, path, tag).content().getBytes(StandardCharsets.UTF_8);
        total += bytes.length;
        if (total > MAX_BYTES) {
          throw new PermanentPublishException("package is too large");
        }
        Files.createDirectories(target.getParent());
        Files.write(target, bytes);
        TarArchiveEntry entry = new TarArchiveEntry(dir.relativize(target).toString());
        entry.setSize(bytes.length);
        tar.putArchiveEntry(entry);
        tar.write(bytes);
        tar.closeArchiveEntry();
      }
    }
  }

  /** The file under {@code dir} for a listed path; a path that leaves {@code dir} is rejected. */
  private static Path inside(Path dir, String path, String packageDir) {
    if (!path.startsWith(packageDir)) {
      throw new PermanentPublishException("package path leaves the package directory");
    }
    Path resolved = dir.resolve(path.substring(packageDir.length())).normalize();
    if (!resolved.startsWith(dir) || resolved.equals(dir)) {
      throw new PermanentPublishException("package path leaves the package directory");
    }
    return resolved;
  }

  private static void discard(Loaded loaded) {
    if (loaded != null) {
      loaded.close();
    }
  }

  /** Deletes a directory tree. A file that cannot be deleted is logged by path only. */
  private static void deleteTree(Path root) {
    if (!Files.exists(root)) {
      return;
    }
    try (Stream<Path> walk = Files.walk(root)) {
      walk.sorted(Comparator.reverseOrder())
          .forEach(path -> {
            try {
              Files.deleteIfExists(path);
            } catch (IOException e) {
              LOG.warn("could not delete a publish temp file {}", path);
            }
          });
    } catch (IOException e) {
      LOG.warn("could not list a publish temp dir {}", root);
    }
  }
}
