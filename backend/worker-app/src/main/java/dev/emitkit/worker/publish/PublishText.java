package dev.emitkit.worker.publish;

/** Text helpers that the publishers share. */
final class PublishText {

  private static final int MAX_SHOWN_VERSION = 64;

  private PublishText() {}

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

  /** The URL without its trailing slashes, so a caller can add exactly one. */
  static String stripTrailingSlashes(String url) {
    String result = url;
    while (result.endsWith("/")) {
      result = result.substring(0, result.length() - 1);
    }
    return result;
  }
}
