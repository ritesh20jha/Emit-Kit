package dev.emitkit.worker.publish;

import dev.emitkit.domain.storage.ArtifactStorage;
import dev.emitkit.domain.storage.StorageException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Stores a publish job's log as an artifact. The text passes through a temp file for the upload.
 */
@Component
@ConditionalOnProperty(prefix = "emitkit.publish.sandbox", name = "enabled", havingValue = "true")
class PublishLogStore {

  private final ArtifactStorage storage;

  PublishLogStore(ArtifactStorage storage) {
    this.storage = storage;
  }

  /** The artifact key of a publish job's log. */
  static String key(String orgId, String jobId) {
    return "publish-logs/" + orgId + "/" + jobId + ".log";
  }

  /**
   * Uploads {@code text} as the log of {@code jobId}. The caller redacts the text first.
   *
   * @return the artifact key
   * @throws StorageException if the upload fails
   */
  String store(String orgId, String jobId, String text) {
    Path file = null;
    try {
      file = Files.createTempFile("publish-log-", ".log");
      Files.writeString(file, text, StandardCharsets.UTF_8);
      String key = key(orgId, jobId);
      storage.put(key, file);
      return key;
    } catch (IOException e) {
      throw new StorageException("the publish log could not be written to a temp file", e);
    } finally {
      delete(file);
    }
  }

  private static void delete(Path file) {
    if (file == null) {
      return;
    }
    try {
      Files.deleteIfExists(file);
    } catch (IOException e) {
      // Nothing secret is in the file name; the temp file is removed by the OS later.
    }
  }
}
