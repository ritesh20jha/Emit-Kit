package dev.emitkit.worker.publish;

/**
 * A publish that cannot succeed as configured or as built: a config mismatch, a missing package or
 * a version mismatch. The job ends FAILED without a retry. The message never contains a secret.
 */
public class PermanentPublishException extends RuntimeException {

  public PermanentPublishException(String message) {
    super(message);
  }
}
