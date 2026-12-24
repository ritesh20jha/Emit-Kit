package dev.emitkit.worker.publish;

import dev.emitkit.common.publish.PublishSecrets;
import dev.emitkit.domain.PublishGenerator;
import dev.emitkit.domain.PublishRegistry;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;

/**
 * Publishes one generated package to one registry. The publish job runner picks the publisher by
 * {@link #registry()}. Each publisher runs its command in the publish sandbox, so the command and
 * the classification of its output are the publisher's own.
 */
public interface RegistryPublisher {

  /** The registry this publisher publishes to. */
  PublishRegistry registry();

  /**
   * The registry config files, keyed by file name. They are packed into the credentials archive and
   * written to {@code /run/publish} in the sandbox. The token appears only in these files.
   */
  Map<String, byte[]> credentialFiles(PublishSecrets secrets, PublishTarget target);

  /** The shell command run in {@code /work} once the package is unpacked there. */
  String command(PublishTarget target);

  /**
   * Maps the sandbox result to an outcome. {@code output} is already redacted.
   *
   * @return the outcome; {@code registryUrl} is set on success when the publisher can name it
   */
  PublishOutcome classify(int exitCode, String output);

  /**
   * Checks the unpacked package before the sandbox runs. Throws {@link PermanentPublishException}
   * when the package does not match the release.
   */
  default void verifyPackage(Path packageDir, PublishTarget target) {}

  /** The directory under the run's output directory that holds this generator's package. */
  default String packageSubdir(PublishGenerator generator) {
    return "sdk/" + generator.name().toLowerCase(Locale.ROOT) + "/";
  }
}
