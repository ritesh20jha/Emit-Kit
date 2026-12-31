package dev.emitkit.gen.csharpsdk;

import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.SecurityScheme;
import dev.emitkit.spec.model.SecurityScheme.Kind;
import dev.emitkit.spec.model.Server;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Values rendered by the C# SDK templates. {@code *Literal} fields are C# string literals, and
 * {@code condition} and {@code apply} fields are C# source that the templates emit verbatim.
 */
record CSharpClientView(
    String packageId,
    String namespace,
    String clientName,
    String title,
    String version,
    String defaultBaseUrl,
    String defaultBaseUrlLiteral,
    boolean hasDefaultBaseUrl,
    List<Credential> credentials,
    List<Resource> resources,
    boolean hasResources) {

  private static final Pattern ABSOLUTE_HTTP_URL =
      Pattern.compile("https?://[^{}\\s\\p{Cc}\\p{Zl}\\p{Zp}]+");

  /**
   * A credential the SDK can send. {@code scheme} is the spec's scheme name, {@code schemeLiteral}
   * the same as a C# literal, {@code setting} the Markdown code span that names the {@code
   * ClientOptions} member that holds the credential, {@code condition} the C# expression that is
   * true when the option is set and {@code apply} the C# statement that sends it.
   */
  record Credential(
      String scheme, String schemeLiteral, String setting, String condition, String apply) {}

  /** A resource class and the client property that holds it. */
  record Resource(String className, String property) {}

  static CSharpClientView of(ApiModel model, GeneratorContext ctx) {
    String packageId = ctx.names().nugetPackageId();
    if (packageId == null || packageId.isBlank()) {
      throw new IllegalStateException("nugetPackageId is required for csharp");
    }
    String clientName = clientName(CSharpNames.typeName(model.info().title()));
    String defaultUrl = defaultBaseUrl(model.servers());
    List<Resource> resources =
        CSharpResourceRenderer.groups(model, clientName).stream()
            .map(group -> new Resource(group.className(), group.property()))
            .toList();
    return new CSharpClientView(
        packageId,
        CSharpNames.namespaceOf(packageId),
        clientName,
        CSharpNames.oneLine(model.info().title()),
        CSharpNames.oneLine(ctx.version()),
        defaultUrl,
        CSharpNames.literal(defaultUrl),
        !defaultUrl.isEmpty(),
        credentials(model.securitySchemes()),
        resources,
        !resources.isEmpty());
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
    return servers.get(0).url();
  }

  /**
   * The C# expression for one {@code security} alternative list, typed as {@code
   * IReadOnlyList<IReadOnlyList<string>>}: {@code new string[][] { new[] { "a", "b" },
   * Array.Empty<string>() }}, or {@code Array.Empty<string[]>()} when there are no alternatives.
   */
  static String securityLiteral(List<List<String>> requirements) {
    if (requirements.isEmpty()) {
      return "Array.Empty<string[]>()";
    }
    String alternatives =
        requirements.stream()
            .map(alternative ->
                alternative.isEmpty()
                    ? "Array.Empty<string>()"
                    : "new[] { "
                        + alternative.stream()
                            .map(CSharpNames::literal)
                            .collect(Collectors.joining(", "))
                        + " }")
            .collect(Collectors.joining(", "));
    return "new string[][] { " + alternatives + " }";
  }

  /** The credentials for the schemes the SDK can send, sorted by scheme name. */
  static List<Credential> credentials(Map<String, SecurityScheme> schemes) {
    return schemes.values().stream()
        .sorted(Comparator.comparing(SecurityScheme::name))
        .map(CSharpClientView::credentialFor)
        .flatMap(Optional::stream)
        .toList();
  }

  private static Optional<Credential> credentialFor(SecurityScheme scheme) {
    String name = scheme.name();
    String plain = CSharpNames.oneLine(name);
    String literal = CSharpNames.literal(name);
    if (isBearer(scheme)) {
      return Optional.of(
          new Credential(
              plain,
              literal,
              "`BearerToken`",
              "_options.BearerToken is not null",
              "SetHeader(request, \"Authorization\", \"Bearer \" + _options.BearerToken!);"));
    }
    if (scheme.kind() == Kind.HTTP && "basic".equalsIgnoreCase(scheme.scheme())) {
      return Optional.of(
          new Credential(
              plain,
              literal,
              "`BasicUsername` and `BasicPassword`",
              "_options.BasicUsername is not null && _options.BasicPassword is not null",
              "SetHeader(request, \"Authorization\", \"Basic \" + BasicToken("
                  + "_options.BasicUsername!, _options.BasicPassword!));"));
    }
    if (scheme.kind() == Kind.API_KEY && scheme.paramName() != null) {
      String param = CSharpNames.literal(scheme.paramName());
      String key = "_options.ApiKeys[" + literal + "]";
      String condition = "_options.ApiKeys.ContainsKey(" + literal + ")";
      String setting = "`ApiKeys[\"" + plain + "\"]`";
      return switch (scheme.in() == null ? "" : scheme.in()) {
        case "header" ->
            Optional.of(
                new Credential(
                    plain,
                    literal,
                    setting,
                    condition,
                    "SetHeader(request, " + param + ", " + key + ");"));
        case "query" ->
            Optional.of(
                new Credential(
                    plain,
                    literal,
                    setting,
                    condition,
                    "SetQuery(query, " + param + ", " + key + ");"));
        case "cookie" ->
            Optional.of(
                new Credential(
                    plain,
                    literal,
                    setting,
                    condition,
                    "AppendCookie(request, " + param + ", " + key + ");"));
        default -> Optional.empty();
      };
    }
    return Optional.empty();
  }

  /**
   * OAuth 2 and OpenID Connect carry an access token as a bearer, as does an HTTP bearer scheme.
   */
  private static boolean isBearer(SecurityScheme scheme) {
    return switch (scheme.kind()) {
      case HTTP -> "bearer".equalsIgnoreCase(scheme.scheme());
      case OAUTH2, OPENID_CONNECT -> true;
      case API_KEY -> false;
    };
  }
}
