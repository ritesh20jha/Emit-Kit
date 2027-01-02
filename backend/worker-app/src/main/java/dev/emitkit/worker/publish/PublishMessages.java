package dev.emitkit.worker.publish;

/** Text that the publishers put into failure messages. */
final class PublishMessages {

  private static final int MAX_SHOWN_VERSION = 64;

  private PublishMessages() {}

  /**
   * A version read from the repo, ready for an error message. Control characters are dropped and
   * the length is capped, so a hostile file cannot break the log line.
   */
  static String shownVersion(String value) {
    StringBuilder shown = new StringBuilder();
    value
        .codePoints()
        .filter(c -> !Character.isISOControl(c))
        .limit(MAX_SHOWN_VERSION)
        .forEach(shown::appendCodePoint);
    return shown.toString();
  }
}
