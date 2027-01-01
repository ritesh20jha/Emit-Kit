package dev.emitkit.gen.kotlinsdk;

import dev.emitkit.spec.naming.Language;
import dev.emitkit.spec.naming.NameStrategy;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/** Names and Kotlin literals for the generated SDK. */
final class KotlinNames {

  /**
   * Type names the generated code and the default imports use; a schema with one of these names
   * gets {@code Model}. The client name is not here: the caller adds it to {@code taken}.
   */
  private static final Set<String> RESERVED_TYPE_NAMES =
      Set.of(
          "Any",
          "ApiException",
          "Array",
          "Boolean",
          "ClientConfig",
          "ContentType",
          "Double",
          "Error",
          "Exception",
          "ExperimentalSerializationApi",
          "HttpClient",
          "HttpMethod",
          "HttpResponse",
          "Int",
          "JsonClassDiscriminator",
          "JsonElement",
          "List",
          "Long",
          "Map",
          "Nothing",
          "OptIn",
          "Pair",
          "SerialName",
          "Serializable",
          "Set",
          "String",
          "Throwable",
          "Unit");

  // Keep in step with KOTLIN_WORDS in spec-engine's ReservedWords.java, which is package-private.
  /** Kotlin hard keywords, which cannot name a package segment. */
  private static final Set<String> HARD_KEYWORDS =
      Set.of(
          "as",
          "break",
          "class",
          "continue",
          "do",
          "else",
          "false",
          "for",
          "fun",
          "if",
          "in",
          "interface",
          "is",
          "null",
          "object",
          "package",
          "return",
          "super",
          "this",
          "throw",
          "true",
          "try",
          "typealias",
          "typeof",
          "val",
          "var",
          "when",
          "while");

  private static final NameStrategy NAMES = NameStrategy.forLanguage(Language.KOTLIN);

  private KotlinNames() {}

  /**
   * The Kotlin type name for {@code raw}: PascalCase from the NameStrategy, with the characters a
   * Kotlin identifier cannot hold dropped, the first letter capitalised again, and {@code Value}
   * when none is left.
   */
  static String typeName(String raw) {
    String name = identifier(NAMES.type(raw), "Value");
    int first = name.codePointAt(0);
    return new StringBuilder()
        .appendCodePoint(Character.toUpperCase(first))
        .append(name.substring(Character.charCount(first)))
        .toString();
  }

  /**
   * The Kotlin member name for {@code raw}: camelCase from the NameStrategy, cleaned as {@link
   * #typeName} is, and backticked when it is a keyword.
   */
  static String memberName(String raw) {
    return backtickIfKeyword(identifier(NAMES.member(raw).replace("`", ""), "value"));
  }

  /** {@code bare} in backticks when it is a Kotlin keyword, as a member name needs. */
  static String backtickIfKeyword(String bare) {
    return NAMES.isReserved(bare) ? "`" + bare + "`" : bare;
  }

  /**
   * {@code name} without the characters a Kotlin identifier cannot hold: only letters and decimal
   * digits in the Basic Multilingual Plane are kept. A leading digit gets {@code _} in front.
   */
  private static String identifier(String name, String fallback) {
    StringBuilder out = new StringBuilder();
    name.codePoints()
        .filter(cp ->
            cp <= Character.MAX_VALUE
                && (Character.isLetter(cp)
                    || Character.getType(cp) == Character.DECIMAL_DIGIT_NUMBER))
        .forEach(out::appendCodePoint);
    if (out.isEmpty()) {
      return fallback;
    }
    boolean digit = Character.getType(out.codePointAt(0)) == Character.DECIMAL_DIGIT_NUMBER;
    return digit ? "_" + out : out.toString();
  }

  /**
   * The package of the SDK: {@code kotlinGroupId} and {@code kotlinArtifactId} joined by {@code .},
   * with each segment lower-cased and stripped to {@code [a-z0-9]}. An empty segment becomes {@code
   * sdk}, a leading digit gets {@code _} in front, and a hard keyword gets {@code _} after.
   */
  static String packageOf(String kotlinGroupId, String kotlinArtifactId) {
    return Arrays.stream((kotlinGroupId + "." + kotlinArtifactId).split("\\.", -1))
        .map(KotlinNames::packageSegment)
        .collect(Collectors.joining("."));
  }

  private static String packageSegment(String segment) {
    String safe = segment.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    if (safe.isEmpty()) {
      return "sdk";
    }
    if (Character.isDigit(safe.charAt(0))) {
      safe = "_" + safe;
    }
    return HARD_KEYWORDS.contains(safe) ? safe + "_" : safe;
  }

  /**
   * Whether the generated code uses {@code name} as a type, so that no model or client takes it.
   */
  static boolean isReservedTypeName(String name) {
    return RESERVED_TYPE_NAMES.contains(name);
  }

  /**
   * {@code name} with {@code Model} appended, repeated, until it is neither a name the generated
   * code uses nor one in {@code taken}. The caller adds each result to {@code taken}, a set that
   * compares names case-insensitively.
   */
  static String safeTypeName(String name, Set<String> taken) {
    String result = name;
    while (isReservedTypeName(result) || taken.contains(result)) {
      result += "Model";
    }
    return result;
  }

  /**
   * {@code member} made unique among {@code used}, and added to it: an underscore is added until
   * the name, without backticks, is new. A keyword is backticked again.
   */
  static String unique(String member, Set<String> used) {
    String bare = member.replace("`", "");
    while (!used.add(bare)) {
      bare += "_";
    }
    return backtickIfKeyword(bare);
  }

  /**
   * A Kotlin string literal for {@code value}, in double quotes. See {@link #templateText} for the
   * escapes.
   */
  static String literal(String value) {
    return "\"" + templateText(value) + "\"";
  }

  /**
   * {@code value} escaped for the inside of a Kotlin string, without the quotes. The backslash, the
   * double quote and the dollar sign are escaped, as are the line breaks and tabs. Other control
   * characters, the DEL character and the Unicode line and paragraph separators become Unicode
   * escapes, since a raw one would end a line. A dollar sign would otherwise start a template.
   */
  static String templateText(String value) {
    var out = new StringBuilder();
    for (char c : value.toCharArray()) {
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        case '$' -> out.append("\\$");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        default -> {
          if (isUnsafeInKotlin(c)) {
            out.append(String.format("\\u%04x", (int) c));
          } else {
            out.append(c);
          }
        }
      }
    }
    return out.toString();
  }

  /**
   * Control characters (C0, DEL and the C1 range) and the Unicode line and paragraph separators.
   */
  private static boolean isUnsafeInKotlin(char c) {
    return Character.isISOControl(c) || c == '\u2028' || c == '\u2029';
  }

  /**
   * {@code value} on one line, for comments and the README: control characters, the Unicode
   * separators and byte order marks become spaces, whitespace runs collapse to one space, and the
   * block comment markers are broken up, since Kotlin block comments nest.
   */
  static String oneLine(String value) {
    String line =
        value.replaceAll("[\\p{Cc}\\p{Zl}\\p{Zp}\\x{FEFF}]", " ").replaceAll("\\s+", " ").strip();
    while (line.contains("/*") || line.contains("*/")) {
      line = line.replace("/*", "/ *").replace("*/", "* /");
    }
    return line;
  }
}
