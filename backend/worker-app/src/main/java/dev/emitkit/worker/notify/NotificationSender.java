package dev.emitkit.worker.notify;

import dev.emitkit.domain.NotificationChannelKind;
import java.util.List;

/**
 * Delivers a notification to one kind of channel. The deliverer picks the sender by {@link
 * #kind()}; at most one sender may exist per kind.
 */
public interface NotificationSender {

  NotificationChannelKind kind();

  /**
   * Sends the message. {@code target} is the decrypted channel target; never put it in an exception
   * message or a log line. {@code recipients} is the filtered list for EMAIL and empty for other
   * kinds.
   *
   * @throws TransientSendException for a failure that may pass on its own
   * @throws PermanentSendException for a failure that will not pass
   */
  void send(NotificationMessage message, String target, List<String> recipients);
}
