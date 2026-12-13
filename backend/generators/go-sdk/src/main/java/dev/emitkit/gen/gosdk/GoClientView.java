package dev.emitkit.gen.gosdk;

import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.Server;
import dev.emitkit.spec.naming.Language;
import dev.emitkit.spec.naming.NameStrategy;
import java.util.List;
import java.util.Locale;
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
    List<GoSecurity.SecurityOption> securityOptions) {

  private static final Pattern ABSOLUTE_HTTP_URL = Pattern.compile("https?://[^{}\\s]+");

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
        GoSecurity.options(model.securitySchemes(), clientName));
  }

  /**
   * The last element of the module path, lower-cased, without characters outside {@code [a-z0-9]}.
   * {@code sdk} is prefixed when that is empty or starts with a digit, and appended when it is a Go
   * keyword.
   */
  static String packageName(String modulePath, NameStrategy go) {
    String last = modulePath.substring(modulePath.lastIndexOf('/') + 1);
    String name = last.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    if (name.isEmpty() || Character.isDigit(name.charAt(0))) {
      name = "sdk" + name;
    }
    return go.isReserved(name) ? name + "sdk" : name;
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

  /** {@code value} on one line with its whitespace collapsed, for comments and headings. */
  static String oneLine(String value) {
    return value.replaceAll("\\s+", " ").strip();
  }
}
