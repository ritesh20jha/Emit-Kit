package dev.emitkit.gen.typescriptsdk;

import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.PackageNames;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.SecurityScheme;
import dev.emitkit.spec.model.SecurityScheme.Kind;
import dev.emitkit.spec.model.Server;
import dev.emitkit.spec.naming.Language;
import dev.emitkit.spec.naming.NameStrategy;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Values rendered by the TypeScript SDK templates. Fields named {@code *Literal} are already quoted
 * as string literals valid in both TypeScript and JSON; the others are plain text.
 *
 * @param className client class name, ending in {@code Client} exactly once
 * @param title single-line API title, safe inside a block comment
 * @param packageName npm package name, scoped when the context has a scope
 * @param packageNameLiteral {@code packageName} as a string literal
 * @param versionLiteral package version as a string literal
 * @param defaultBaseUrlLiteral default base URL as a string literal, or {@code ""} when none
 * @param defaultBaseUrl default base URL as plain text, or {@code ""} when none
 * @param hasDefaultBaseUrl whether a default base URL exists
 * @param baseUrlAdvice plain-text sentence telling the caller what base URL to pass
 * @param baseUrlErrorLiteral the constructor's error message as a string literal
 * @param hasApiKey whether the API declares a header or query apiKey scheme
 * @param hasBearer whether the API declares an HTTP bearer, OAuth2 or OpenID Connect scheme
 * @param hasBasic whether the API declares an HTTP basic scheme
 * @param securitySchemes one object literal per declared scheme the SDK can authenticate with,
 *     keyed by the scheme name that operations use
 * @param resources one resource per file, each exposed as a client property
 * @param generateTests whether the package includes the generated tests and their runner
 * @param vitestVersionLiteral the test runner's version as a string literal
 */
record TsClientView(
    String className,
    String title,
    String packageName,
    String packageNameLiteral,
    String versionLiteral,
    String defaultBaseUrlLiteral,
    String defaultBaseUrl,
    boolean hasDefaultBaseUrl,
    String baseUrlAdvice,
    String baseUrlErrorLiteral,
    boolean hasApiKey,
    boolean hasBearer,
    boolean hasBasic,
    List<Literal> securitySchemes,
    List<TsResources.Group> resources,
    boolean generateTests,
    String vitestVersionLiteral) {

  private static final Pattern ABSOLUTE_HTTP_URL = Pattern.compile("https?://[^{}\\s]+");

  /** A quoted name rendered verbatim into the template. */
  record Literal(String text) {}

  static TsClientView of(ApiModel model, GeneratorContext ctx) {
    String className = className(model);
    PackageNames names = ctx.names();
    String scope = names.npmScope();
    String packageName =
        scope == null || scope.isEmpty() ? names.npmName() : "@" + scope + "/" + names.npmName();
    List<SecurityScheme> schemes = List.copyOf(model.securitySchemes().values());
    String defaultUrl = defaultBaseUrl(model.servers());
    String advice = baseUrlAdvice(model.servers());
    return new TsClientView(
        className,
        docText(model.info().title()),
        packageName,
        quote(packageName),
        quote(ctx.version()),
        quote(defaultUrl),
        defaultUrl,
        !defaultUrl.isEmpty(),
        advice,
        quote(className + ": baseUrl is required. " + advice),
        schemes.stream().anyMatch(TsClientView::isApiKeyScheme),
        schemes.stream().anyMatch(TsClientView::isBearerScheme),
        schemes.stream()
            .anyMatch(s -> s.kind() == Kind.HTTP && "basic".equalsIgnoreCase(s.scheme())),
        authSchemes(schemes),
        TsResources.groups(model),
        ctx.options().generateTests(),
        quote(TsTests.VITEST_VERSION));
  }

  /** The client class name for {@code model}, from its title. */
  static String className(ApiModel model) {
    return clientName(NameStrategy.forLanguage(Language.TYPESCRIPT).type(model.info().title()));
  }

  /**
   * An apiKey scheme the SDK can send: its key goes in a header, a cookie or a query parameter,
   * under the name the scheme declares.
   */
  private static boolean isApiKeyScheme(SecurityScheme scheme) {
    return scheme.kind() == Kind.API_KEY
        && scheme.paramName() != null
        && ("header".equals(scheme.in())
            || "cookie".equals(scheme.in())
            || "query".equals(scheme.in()));
  }

  /**
   * How each declared scheme the SDK can authenticate with sends its credential, as TypeScript
   * object literals keyed by scheme name. Operations name these schemes in their security
   * requirement, and the client sends only those.
   */
  static List<Literal> authSchemes(List<SecurityScheme> schemes) {
    List<Literal> out = new ArrayList<>();
    for (SecurityScheme scheme : schemes) {
      if (isApiKeyScheme(scheme)) {
        out.add(
            new Literal(
                quote(scheme.name())
                    + ": { kind: \"apiKey\", location: \""
                    + scheme.in()
                    + "\", name: "
                    + quote(scheme.paramName())
                    + " }"));
      } else if (isBearerScheme(scheme)) {
        out.add(new Literal(quote(scheme.name()) + ": { kind: \"bearer\" }"));
      } else if (scheme.kind() == Kind.HTTP && "basic".equalsIgnoreCase(scheme.scheme())) {
        out.add(new Literal(quote(scheme.name()) + ": { kind: \"basic\" }"));
      }
    }
    return List.copyOf(out);
  }

  /** HTTP bearer, OAuth2 and OpenID Connect schemes all carry an access token as a bearer. */
  private static boolean isBearerScheme(SecurityScheme scheme) {
    return switch (scheme.kind()) {
      case HTTP -> "bearer".equalsIgnoreCase(scheme.scheme());
      case OAUTH2, OPENID_CONNECT -> true;
      case API_KEY -> false;
    };
  }

  /**
   * The first server when it is an absolute http(s) URL without template variables, else empty. The
   * parser fills in a relative {@code /} server when the document declares none, and a relative URL
   * cannot be the base of an SDK request, so only absolute URLs become the default.
   */
  static String defaultBaseUrl(List<Server> servers) {
    if (servers.isEmpty() || !ABSOLUTE_HTTP_URL.matcher(servers.get(0).url()).matches()) {
      return "";
    }
    return servers.get(0).url();
  }

  /**
   * What the caller must pass when there is no default base URL. A relative or templated first
   * server is named in the sentence, with an example of a full URL.
   */
  static String baseUrlAdvice(List<Server> servers) {
    if (!defaultBaseUrl(servers).isEmpty()) {
      return "Pass a non-empty base URL.";
    }
    if (servers.isEmpty() || servers.get(0).url().equals("/")) {
      return "The API declares no absolute server URL. Pass the full base URL, e.g. "
          + "https://api.example.com.";
    }
    String url = servers.get(0).url();
    boolean templated = url.contains("{");
    String reason = templated ? "has template variables" : "is not an absolute http(s) URL";
    String example = "https://api.example.com" + (url.startsWith("/") && !templated ? url : "");
    return "The first server, "
        + url
        + ", "
        + reason
        + ". Pass the full base URL, e.g. "
        + example
        + ".";
  }

  /** Appends {@code Client} unless the name already ends with it. */
  static String clientName(String typeName) {
    return typeName.endsWith("Client") ? typeName : typeName + "Client";
  }

  /** Collapses whitespace and neutralises {@code *\/} so the text cannot close a block comment. */
  static String docText(String text) {
    return text.replaceAll("\\s+", " ").replace("*/", "*\\/").strip();
  }

  /**
   * Renders {@code value} as a double-quoted string literal. Backslashes, quotes, control
   * characters and the line and paragraph separators are escaped, so no value can end the literal.
   */
  static String quote(String value) {
    StringBuilder out = new StringBuilder("\"");
    for (char c : value.toCharArray()) {
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        default -> {
          if (c < 0x20 || c == 0x2028 || c == 0x2029) {
            out.append(String.format("\\u%04X", (int) c));
          } else {
            out.append(c);
          }
        }
      }
    }
    return out.append('"').toString();
  }
}
