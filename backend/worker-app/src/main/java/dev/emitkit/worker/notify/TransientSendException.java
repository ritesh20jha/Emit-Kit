package dev.emitkit.worker.notify;

/** A send that failed for a reason that may pass on its own: retry it after a pause. */
public class TransientSendException extends RuntimeException {

  public TransientSendException(String message) {
    super(message);
  }

  public TransientSendException(String message, Throwable cause) {
    super(message, cause);
  }
}
