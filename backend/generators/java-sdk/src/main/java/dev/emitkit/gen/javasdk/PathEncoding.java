package dev.emitkit.gen.javasdk;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Percent-encoding that the generated Java code and its tests write into request paths. Generators
 * may not use {@code java.net}, so the byte rules are written out here, and {@link JavaTests} and
 * {@link JavaResourceRenderer} share them.
 */
final class PathEncoding {

  private static final char[] HEX = "0123456789ABCDEF".toCharArray();

  /**
   * ASCII that a URI path may not contain, so URI.create rejects it; every other ASCII mark stays
   * as written.
   */
  private static final String ILLEGAL_ASCII = "\"<>\\^`{|}[]%";

  private PathEncoding() {}

  /**
   * A literal piece of a path template, made a valid URI path. Spaces, controls, DEL, non-ASCII and
   * the characters in {@link #ILLEGAL_ASCII} (the double quote, {@code < > \ ^ ` { | } [ ]}) are
   * written as UTF-8 %XX; a {@code %} that does not start a valid pair is written as %25. Existing
   * %XX, and the reserved marks such as {@code / : ? # & = + , ; ! $ ' ( ) *}, stay as written.
   * Ordinary paths come out unchanged.
   */
  static String encodeLiteral(String text) {
    StringBuilder out = new StringBuilder(text.length());
    int i = 0;
    while (i < text.length()) {
      int cp = text.codePointAt(i);
      if (cp == '%' && isHexDigit(text, i + 1) && isHexDigit(text, i + 2)) {
        out.append(text, i, i + 3);
        i += 3;
      } else if (needsEncoding(cp)) {
        // A surrogate pair is one code point, so it becomes four UTF-8 bytes, not two of '?'.
        for (byte b : new String(Character.toChars(cp)).getBytes(UTF_8)) {
          appendPercentByte(out, b);
        }
        i += Character.charCount(cp);
      } else {
        out.appendCodePoint(cp);
        i += Character.charCount(cp);
      }
    }
    return out.toString();
  }

  /** Appends one byte as %XX with uppercase hex digits. */
  static void appendPercentByte(StringBuilder out, byte b) {
    out.append('%').append(HEX[(b >> 4) & 0xF]).append(HEX[b & 0xF]);
  }

  private static boolean needsEncoding(int cp) {
    return cp <= 0x20 || cp >= 0x7F || (cp < 0x80 && ILLEGAL_ASCII.indexOf(cp) >= 0);
  }

  private static boolean isHexDigit(String text, int index) {
    if (index >= text.length()) {
      return false;
    }
    char c = text.charAt(index);
    return (c >= '0' && c <= '9') || (c >= 'A' && c <= 'F') || (c >= 'a' && c <= 'f');
  }
}
