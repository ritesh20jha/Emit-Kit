package dev.emitkit.gen.kotlinsdk;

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
import java.util.stream.Stream;

/**
 * Values rendered by the Kotlin SDK templates. {@code *Literal} fields are Kotlin string literals,
 * and {@code condition} and {@code apply} fields are Kotlin source that the templates emit
 * verbatim.
 */
record KotlinClientView(
    String packageName,
    String clientName,
    String title,
    String version,
    String coordinates,
    String groupLiteral,
    String artifactLiteral,
    String versionLiteral,
    String defaultBaseUrl,
    String defaultBaseUrlLiteral,
    boolean hasDefaultBaseUrl,
    List<Credential> credentials,
    boolean hasCredentials,
    List<String> imports,
    List<ClientResource> resources) {

  private static final String HTTP_CLIENT = "io.ktor.client.HttpClient";
  private static final String CIO_ENGINE = "io.ktor.client.engine.cio.CIO";

  private static final Pattern ABSOLUTE_HTTP_URL =
      Pattern.compile("https?://[^{}\\s\\p{Cc}\\p{Zl}\\p{Zp}]+");

  /**
   * A credential the SDK can send. {@code scheme} is the spec's scheme name, {@code schemeLiteral}
   * the same as a Kotlin literal, {@code setting} the Markdown code span that names the {@code
   * ClientConfig} member that holds the credential, {@code condition} the Kotlin expression that is
   * true when the credential is set, and {@code apply} the Kotlin statement that sends it on {@code
   * request}.
   */
  record Credential(
      String scheme, String schemeLiteral, String setting, String condition, String apply) {}

  /** A property of the client that holds the resource class of one tag. */
  record ClientResource(String name, String className) {}

  static KotlinClientView of(ApiModel model, GeneratorContext ctx) {
    String group = requireName(ctx.names().kotlinGroupId(), "kotlinGroupId");
    String artifact = requireName(ctx.names().kotlinArtifactId(), "kotlinArtifactId");
    String packageName = KotlinNames.packageOf(group, artifact);
    String defaultUrl = defaultBaseUrl(model.servers());
    List<Credential> credentials = credentials(model.securitySchemes());
    List<ClientResource> resources =
        KotlinResourceRenderer.groups(model).stream()
            .map(g -> new ClientResource(g.property(), g.className()))
            .toList();
    List<String> imports =
        Stream.concat(
                Stream.of(HTTP_CLIENT, CIO_ENGINE),
                resources.stream().map(r -> packageName + ".resources." + r.className()))
            .sorted()
            .toList();
    return new KotlinClientView(
        packageName,
        clientName(KotlinNames.typeName(model.info().title())),
        KotlinNames.oneLine(model.info().title()),
        KotlinNames.oneLine(ctx.version()),
        KotlinNames.oneLine(group + ":" + artifact + ":" + ctx.version()),
        KotlinNames.literal(group),
        KotlinNames.literal(artifact),
        KotlinNames.literal(ctx.version()),
        defaultUrl,
        KotlinNames.literal(defaultUrl),
        !defaultUrl.isEmpty(),
        credentials,
        !credentials.isEmpty(),
        imports,
        resources);
  }

  private static String requireName(String value, String property) {
    if (value == null || value.isBlank()) {
      throw new IllegalStateException(property + " is required for kotlin");
    }
    return value;
  }

  /**
   * Appends {@code Client} unless the name already ends with it. A name that the generated code
   * uses as a type gets {@code Api} before the suffix, so that {@code HttpClient} becomes {@code
   * HttpApiClient} and does not clash with Ktor's.
   */
  static String clientName(String typeName) {
    String base =
        typeName.endsWith("Client")
            ? typeName.substring(0, typeName.length() - "Client".length())
            : typeName;
    String name = base + "Client";
    return KotlinNames.isReservedTypeName(name) ? base + "ApiClient" : name;
  }

  /** The first server when it is an absolute http(s) URL without template variables, else empty. */
  static String defaultBaseUrl(List<Server> servers) {
    if (servers.isEmpty() || !ABSOLUTE_HTTP_URL.matcher(servers.get(0).url()).matches()) {
      return "";
    }
    return servers.get(0).url();
  }

  /** The credentials for the schemes the SDK can send, sorted by scheme name. */
  static List<Credential> credentials(Map<String, SecurityScheme> schemes) {
    return schemes.values().stream()
        .sorted(Comparator.comparing(SecurityScheme::name))
        .map(KotlinClientView::credentialFor)
        .flatMap(Optional::stream)
        .toList();
  }

  private static Optional<Credential> credentialFor(SecurityScheme scheme) {
    String plain = KotlinNames.oneLine(scheme.name());
    String literal = KotlinNames.literal(scheme.name());
    if (isBearer(scheme)) {
      return Optional.of(
          new Credential(
              plain,
              literal,
              "`bearerToken`",
              "config.bearerToken != null",
              "request.headers.set(HttpHeaders.Authorization, \"Bearer \" + config.bearerToken!!)"));
    }
    if (scheme.kind() == Kind.HTTP && "basic".equalsIgnoreCase(scheme.scheme())) {
      return Optional.of(
          new Credential(
              plain,
              literal,
              "`basicUsername` and `basicPassword`",
              "config.basicUsername != null && config.basicPassword != null",
              "request.headers.set(HttpHeaders.Authorization, \"Basic \" + basicToken("
                  + "config.basicUsername!!, config.basicPassword!!))"));
    }
    if (scheme.kind() == Kind.API_KEY
        && scheme.paramName() != null
        && !scheme.paramName().isBlank()) {
      String param = KotlinNames.literal(scheme.paramName());
      String key = "config.apiKeys.getValue(" + literal + ")";
      String condition = "config.apiKeys.containsKey(" + literal + ")";
      String setting = "`apiKeys[\"" + plain + "\"]`";
      return switch (scheme.in() == null ? "" : scheme.in()) {
        case "header" ->
            Optional.of(
                new Credential(
                    plain,
                    literal,
                    setting,
                    condition,
                    "request.headers.set(" + param + ", " + key + ")"));
        case "query" ->
            Optional.of(
                new Credential(
                    plain,
                    literal,
                    setting,
                    condition,
                    "request.url.parameters.set(" + param + ", " + key + ")"));
        case "cookie" ->
            Optional.of(
                new Credential(
                    plain,
                    literal,
                    setting,
                    condition,
                    "appendCookie(request, " + param + ", " + key + ")"));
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
