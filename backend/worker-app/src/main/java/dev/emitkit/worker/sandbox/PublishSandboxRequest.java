package dev.emitkit.worker.sandbox;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/**
 * One publish sandbox run.
 *
 * @param image the publisher image; null uses {@code emitkit.publish.sandbox.image}
 * @param inputTar tar of the package files, copied to {@code /work/in.tar}
 * @param credentialsTar tar of the registry config files; held in memory only
 * @param secretValues exact values to mask in the output
 * @param command run in {@code /work} after the credentials are unpacked
 * @param timeout limit on the running container; null uses {@code emitkit.publish.sandbox.timeout}
 */
public record PublishSandboxRequest(
    String image,
    Path inputTar,
    byte[] credentialsTar,
    List<String> secretValues,
    String command,
    Duration timeout) {

  /** Prints only the image and timeout, never the secrets, the credentials or the command. */
  @Override
  public String toString() {
    return "PublishSandboxRequest[image=" + image + ", timeout=" + timeout + "]";
  }
}
