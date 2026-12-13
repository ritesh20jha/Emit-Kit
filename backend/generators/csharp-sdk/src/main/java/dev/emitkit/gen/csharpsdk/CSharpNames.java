package dev.emitkit.gen.csharpsdk;

import dev.emitkit.spec.naming.Language;
import dev.emitkit.spec.naming.NameStrategy;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/** Names and C# literals for the generated SDK. */
final class CSharpNames {

  /** Type names the generated code uses; a schema with one of these names gets {@code Model}. */
  private static final Set<String> RESERVED_TYPE_NAMES =
      Set.of(
          "ApiException",
          "CancellationToken",
          "ClientOptions",
          "DateOnly",
          "DateTimeOffset",
          "Dictionary",
          "Exception",
          "HttpClient",
          "HttpMethod",
          "JsonNode",
          "KeyValuePair",
          "List",
          "Object",
          "String",
          "Task",
          "Transport",
          "Uri");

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

  /**
   * A C# regular string literal for {@code value}, with quotes and the control characters escaped.
   */
  static String literal(String value) {
    var out = new StringBuilder("\"");
    for (char c : value.toCharArray()) {
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        default -> {
          if (c < 0x20 || c == 0x7F) {
            out.append(String.format("\\u%04x", (int) c));
          } else {
            out.append(c);
          }
        }
      }
    }
    return out.append('"').toString();
  }

  /**
   * {@code value} on one line, for comments and the README: control characters and byte order marks
   * become spaces, and whitespace runs collapse to one space.
   */
  static String oneLine(String value) {
    return value.replaceAll("[\\p{Cc}\\x{FEFF}]", " ").replaceAll("\\s+", " ").strip();
  }
}
