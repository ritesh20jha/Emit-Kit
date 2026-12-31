package dev.emitkit.worker.notify;

/** A send that will fail the same way again, such as a rejected recipient: do not retry it. */
public class PermanentSendException extends RuntimeException {

  public PermanentSendException(String message) {
    super(message);
  }

  public PermanentSendException(String message, Throwable cause) {
    super(message, cause);
  }
}
