package dev.emitkit.gen.gosdk;

import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.Server;
import dev.emitkit.spec.naming.Language;
import dev.emitkit.spec.naming.NameStrategy;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Values rendered by the Go SDK templates. {@code *Literal} fields are Go string literals, and
 * {@code text} fields are Go source that the templates emit verbatim.
 */
record GoClientView(
    String packageName,
    String modulePath,
    String clientName,
    String title,
    String version,
    String defaultBaseUrl,
    String defaultBaseUrlLiteral,
    boolean hasDefaultBaseUrl,
    List<GoSecurity.SecurityOption> securityOptions,
    List<ServiceField> services,
    boolean hasServices) {

  /**
   * A service the client holds. {@code name} is the field, {@code type} the service type, and
   * {@code pad} the spaces after the name that align the field names of the struct.
   */
  record ServiceField(String name, String type, String pad) {}

  private static final Pattern ABSOLUTE_HTTP_URL = Pattern.compile("https?://[^{}\\s]+");

  /** Go predeclared identifiers: a package with one of these names would shadow them. */
  private static final Set<String> PREDECLARED =
      Set.of(
          "any",
          "append",
          "bool",
          "byte",
          "cap",
          "clear",
          "close",
          "comparable",
          "complex",
          "complex128",
          "complex64",
          "copy",
          "delete",
          "error",
          "false",
          "float32",
          "float64",
          "imag",
          "int",
          "int16",
          "int32",
          "int64",
          "int8",
          "iota",
          "len",
          "make",
          "max",
          "min",
          "new",
          "nil",
          "panic",
          "print",
          "println",
          "real",
          "recover",
          "rune",
          "string",
          "true",
          "uint",
          "uint16",
          "uint32",
          "uint64",
          "uint8",
          "uintptr");

  static GoClientView of(ApiModel model, GeneratorContext ctx) {
    String modulePath = ctx.names().goModulePath();
    if (modulePath == null || modulePath.isBlank()) {
      throw new IllegalStateException("goModulePath is required for go");
    }
    NameStrategy go = NameStrategy.forLanguage(Language.GO);
    String clientName = clientName(go.type(model.info().title()));
    String defaultUrl = defaultBaseUrl(model.servers());
    return new GoClientView(
        packageName(modulePath, go),
        modulePath,
        clientName,
        oneLine(model.info().title()),
        ctx.version(),
        defaultUrl,
        goString(defaultUrl),
        !defaultUrl.isEmpty(),
        GoSecurity.options(model.securitySchemes(), clientName),
        List.of(),
        false);
  }

  /** This view with the services that the client holds, in the given order. */
  GoClientView withServices(List<ServiceField> services) {
    return new GoClientView(
        packageName,
        modulePath,
        clientName,
        title,
        version,
        defaultBaseUrl,
        defaultBaseUrlLiteral,
        hasDefaultBaseUrl,
        securityOptions,
        services,
        !services.isEmpty());
  }

  /**
   * The package name for a module path. The element is the last one of the path, or the one before
   * a major-version suffix such as {@code /v2}; a {@code .vN} suffix (gopkg.in style) is dropped.
   * The name is lower-cased and keeps only {@code [a-z0-9]}. {@code sdk} is prefixed when the
   * result is empty or starts with a digit, and appended when it is a Go keyword, {@code main} or a
   * predeclared identifier.
   */
  static String packageName(String modulePath, NameStrategy go) {
    String[] elements = modulePath.split("/", -1);
    int last = elements.length - 1;
    int chosen = last > 0 && elements[last].matches("v[0-9]+") ? last - 1 : last;
    String element = elements[chosen].replaceAll("\\.v[0-9]+$", "");
    String name = element.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    if (name.isEmpty() || Character.isDigit(name.charAt(0))) {
      name = "sdk" + name;
    }
    boolean clashes = go.isReserved(name) || name.equals("main") || PREDECLARED.contains(name);
    return clashes ? name + "sdk" : name;
  }

  /** Appends {@code Client} unless the name already ends with it. */
  static String clientName(String typeName) {
    return typeName.endsWith("Client") ? typeName : typeName + "Client";
  }

  /** The first server when it is an absolute http(s) URL without template variables, else empty. */
  static String defaultBaseUrl(List<Server> servers) {
    if (servers.isEmpty() || !ABSOLUTE_HTTP_URL.matcher(servers.get(0).url()).matches()) {
      return "";
    }
    String url = servers.get(0).url();
    return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
  }

  /** A Go interpreted string literal for {@code value}. */
  static String goString(String value) {
    StringBuilder out = new StringBuilder("\"");
    for (char c : value.toCharArray()) {
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        case '\uFEFF' -> out.append("\\ufeff");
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
   * {@code value} on one line, for comments and headings: control characters and byte order marks
   * become spaces, and whitespace runs collapse to one space.
   */
  static String oneLine(String value) {
    return value.replaceAll("[\\p{Cc}\\x{FEFF}]", " ").replaceAll("\\s+", " ").strip();
  }
}
