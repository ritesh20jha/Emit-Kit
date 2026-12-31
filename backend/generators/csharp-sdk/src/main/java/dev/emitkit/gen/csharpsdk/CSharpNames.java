package dev.emitkit.gen.csharpsdk;

import dev.emitkit.spec.naming.Language;
import dev.emitkit.spec.naming.NameStrategy;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/** Names and C# literals for the generated SDK. */
final class CSharpNames {

  /**
   * Type names the generated code uses, and the members of a generated enum or converter, which a
   * type of the same name would clash with. A schema with one of these names gets {@code Model}.
   */
  private static final Set<String> RESERVED_TYPE_NAMES =
      Set.of(
          "Array",
          "ApiException",
          "CancellationToken",
          "ClientOptions",
          "Convert",
          "Converter",
          "DateOnly",
          "DateTimeOffset",
          "Clone",
          "Dictionary",
          "Encoding",
          "Enumerable",
          "EqualityContract",
          "Equals",
          "Exception",
          "Finalize",
          "GetHashCode",
          "GetType",
          "HttpClient",
          "HttpMethod",
          "JsonArray",
          "JsonConverter",
          "JsonDocument",
          "JsonElement",
          "JsonException",
          "JsonIgnore",
          "JsonIgnoreCondition",
          "JsonNode",
          "JsonObject",
          "JsonPropertyName",
          "JsonSerializer",
          "JsonSerializerOptions",
          "JsonTokenType",
          "JsonValueKind",
          "KeyValuePair",
          "List",
          "MemberwiseClone",
          "Object",
          "PrintMembers",
          "ReferenceEquals",
          "StringBuilder",
          "StringContent",
          "String",
          "Task",
          "ToString",
          "Transport",
          "Type",
          "Uri",
          "Utf8JsonReader",
          "Utf8JsonWriter",
          "Value");

  private static final NameStrategy CSHARP = NameStrategy.forLanguage(Language.CSHARP);

  private CSharpNames() {}

  /**
   * The namespace for a package ID: each {@code .}-separated segment with the characters outside
   * {@code [A-Za-z0-9_]} replaced by {@code _}, {@code _} in front of a segment that starts with a
   * digit or is empty, and {@code @} in front of a C# keyword.
   */
  static String namespaceOf(String packageId) {
    return Arrays.stream(packageId.split("\\.", -1))
        .map(CSharpNames::identifier)
        .collect(Collectors.joining("."));
  }

  private static String identifier(String segment) {
    String safe = segment.replaceAll("[^A-Za-z0-9_]", "_");
    if (safe.isEmpty() || Character.isDigit(safe.charAt(0))) {
      safe = "_" + safe;
    }
    return CSHARP.isReserved(safe) ? "@" + safe : safe;
  }

  /**
   * {@code name} with {@code Model} appended, repeated, until it is neither a name the generated
   * code uses nor one in {@code taken}. The caller adds each result to {@code taken}.
   */
  static String safeTypeName(String name, Set<String> taken) {
    String result = name;
    while (RESERVED_TYPE_NAMES.contains(result) || taken.contains(result)) {
      result += "Model";
    }
    return result;
  }

  /** The C# type name for a spec name, made of identifier characters only. */
  static String typeName(String raw) {
    return sanitised(CSHARP.type(raw));
  }

  /** The C# member name for a spec name, made of identifier characters only. */
  static String memberName(String raw) {
    return sanitised(CSHARP.member(raw));
  }

  /**
   * {@code name} with only the characters a C# identifier can hold: letters, decimal and letter
   * digits, and underscores, all in the basic plane. The NameStrategy keeps other numbers such as
   * superscripts, and letters above U+FFFF, which C# rejects (CS1056). A leading {@code @} is kept,
   * an underscore goes in front of a leading decimal digit, and a name with nothing left becomes
   * {@code Value}.
   */
  private static String sanitised(String name) {
    boolean escaped = name.startsWith("@");
    String kept =
        name.substring(escaped ? 1 : 0)
            .codePoints()
            .filter(c ->
                c <= 0xFFFF
                    && (Character.isLetter(c)
                        || c == '_'
                        || Character.getType(c) == Character.LETTER_NUMBER
                        || Character.getType(c) == Character.DECIMAL_DIGIT_NUMBER))
            .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
            .toString();
    if (kept.isEmpty()) {
      return "Value";
    }
    boolean digitFirst = Character.getType(kept.codePointAt(0)) == Character.DECIMAL_DIGIT_NUMBER;
    return (escaped ? "@" : "") + (digitFirst ? "_" + kept : kept);
  }

  /**
   * A C# regular string literal for {@code value}. Quotes and backslashes are escaped, as are the
   * control characters, U+2028 and U+2029: C# reads those last two as new lines, so a raw one would
   * end a literal or a {@code //} comment.
   */
  static String literal(String value) {
    return "\"" + escaped(value) + "\"";
  }

  /**
   * {@code value} as the text of a C# interpolated string: the literal's escapes, with braces
   * doubled.
   */
  static String interpolatedText(String value) {
    return escaped(value).replace("{", "{{").replace("}", "}}");
  }

  /** Whether {@code name} is a C# keyword, which a parameter name must escape with {@code @}. */
  static boolean isKeyword(String name) {
    return CSHARP.isReserved(name);
  }

  /**
   * {@code base} with {@code _} appended until it is neither in {@code reserved} nor in {@code
   * used}, which it joins.
   */
  static String unique(String base, Set<String> reserved, Set<String> used) {
    String name = base;
    while (reserved.contains(name) || used.contains(name)) {
      name += "_";
    }
    used.add(name);
    return name;
  }

  /** {@code value} with the C# escapes applied, without the quotes. */
  private static String escaped(String value) {
    var out = new StringBuilder();
    for (char c : value.toCharArray()) {
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        default -> {
          if (isUnsafeInCSharp(c)) {
            out.append(String.format("\\u%04x", (int) c));
          } else {
            out.append(c);
          }
        }
      }
    }
    return out.toString();
  }

  /** Control characters (C0, DEL, C1) and the Unicode line and paragraph separators. */
  private static boolean isUnsafeInCSharp(char c) {
    return Character.isISOControl(c) || c == '\u2028' || c == '\u2029';
  }

  /**
   * {@code value} on one line, for comments and the README: control characters, the Unicode
   * separators and byte order marks become spaces, and whitespace runs collapse to one space.
   */
  static String oneLine(String value) {
    return value
        .replaceAll("[\\p{Cc}\\p{Zl}\\p{Zp}\\x{FEFF}]", " ")
        .replaceAll("\\s+", " ")
        .strip();
  }
}
