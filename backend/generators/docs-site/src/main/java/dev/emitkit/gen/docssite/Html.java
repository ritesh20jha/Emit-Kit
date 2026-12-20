package dev.emitkit.gen.docssite;

/**
 * HTML escaping for values that land in HTML text or in attribute values. The templates do not
 * escape, so every such value is escaped here first.
 */
final class Html {

  private Html() {}

  /** Escapes {@code & < > " '}. */
  static String escape(String text) {
    return text.replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;");
  }
}
