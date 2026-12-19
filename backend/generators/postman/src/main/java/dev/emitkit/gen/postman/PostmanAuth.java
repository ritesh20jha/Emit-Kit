package dev.emitkit.gen.postman;

import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.Operation;
import dev.emitkit.spec.model.SecurityScheme;
import dev.emitkit.spec.model.SecurityScheme.Kind;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Maps security schemes to Postman auth and to environment variables. A Postman request holds one
 * auth, so only the first scheme of an operation's first alternative sets it. The environment lists
 * every declared scheme, used or not, and never a secret value.
 */
final class PostmanAuth {

  private static final String NOAUTH = "noauth";
  private static final String COOKIE = "cookie";

  private final Map<String, SecurityScheme> schemes;

  PostmanAuth(ApiModel model) {
    this.schemes = model.securitySchemes();
  }

  /** The request's auth: the scheme that authenticates the operation, or noauth. */
  Map<String, Object> requestAuth(Operation op) {
    @Nullable SecurityScheme scheme = authScheme(op);
    if (scheme == null) {
      return noauth();
    }
    return switch (scheme.kind()) {
      case API_KEY -> apiKeyAuth(scheme);
      case HTTP -> isBasic(scheme) ? basic(scheme) : bearer(scheme);
      case OAUTH2, OPENID_CONNECT -> bearer(scheme);
    };
  }

  /**
   * The Cookie entries the operation's auth adds to the request's Cookie header: one {@code
   * name={{scheme}}} when the authenticating scheme is an api key in a cookie, else none.
   */
  List<String> cookieEntries(Operation op) {
    @Nullable SecurityScheme scheme = authScheme(op);
    if (scheme == null || !COOKIE.equals(apiKeyLocation(scheme))) {
      return List.of();
    }
    return List.of(scheme.paramName() + "=" + variable(scheme.name()));
  }

  /** The secret entries of every declared scheme, in declaration order, with empty values. */
  List<Map<String, Object>> environmentValues() {
    var values = new ArrayList<Map<String, Object>>();
    for (SecurityScheme scheme : schemes.values()) {
      for (String key : secretKeys(scheme)) {
        values.add(
            PostmanCollection.object("key", key, "value", "", "type", "secret", "enabled", true));
      }
    }
    return values;
  }

  /**
   * The scheme that authenticates the request: the first scheme of the first alternative. Null when
   * the operation needs no credentials, the alternative is empty, or the scheme is not declared.
   */
  private @Nullable SecurityScheme authScheme(Operation op) {
    if (op.security().isEmpty() || op.securityRequirements().isEmpty()) {
      return null;
    }
    List<String> alternative = op.securityRequirements().getFirst();
    if (alternative.isEmpty()) {
      return null;
    }
    return schemes.get(alternative.getFirst());
  }

  private static Map<String, Object> apiKeyAuth(SecurityScheme scheme) {
    @Nullable String location = apiKeyLocation(scheme);
    if (location == null || COOKIE.equals(location)) {
      return noauth();
    }
    return auth(
        "apikey", "key", scheme.paramName(), "value", variable(scheme.name()), "in", location);
  }

  /**
   * The location of an api key, lower-cased: header, query or cookie. Null for any other scheme, an
   * api key without a parameter name, or an api key in any other location.
   */
  private static @Nullable String apiKeyLocation(SecurityScheme scheme) {
    if (scheme.kind() != Kind.API_KEY || scheme.paramName() == null || scheme.in() == null) {
      return null;
    }
    String in = scheme.in().toLowerCase(Locale.ROOT);
    return switch (in) {
      case "header", "query", COOKIE -> in;
      default -> null;
    };
  }

  private static Map<String, Object> bearer(SecurityScheme scheme) {
    return auth("bearer", "token", variable(scheme.name() + "Token"));
  }

  private static Map<String, Object> basic(SecurityScheme scheme) {
    return auth(
        "basic",
        "username",
        variable(scheme.name() + "Username"),
        "password",
        variable(scheme.name() + "Password"));
  }

  /** The environment keys a scheme's secrets are stored under. */
  private static List<String> secretKeys(SecurityScheme scheme) {
    String name = scheme.name();
    if (scheme.kind() == Kind.API_KEY) {
      return List.of(name);
    }
    if (isBasic(scheme)) {
      return List.of(name + "Username", name + "Password");
    }
    return List.of(name + "Token");
  }

  /** Basic is the only HTTP scheme with its own auth; any other HTTP scheme is sent as bearer. */
  private static boolean isBasic(SecurityScheme scheme) {
    return scheme.kind() == Kind.HTTP && "basic".equalsIgnoreCase(scheme.scheme());
  }

  private static String variable(String key) {
    return "{{" + key + "}}";
  }

  private static Map<String, Object> noauth() {
    return PostmanCollection.object("type", NOAUTH);
  }

  /**
   * An auth block in the v2.1 attribute-array form: the type, then an array under that type name of
   * {@code {key, value, type}} entries, in the order given.
   */
  private static Map<String, Object> auth(String type, Object... keysAndValues) {
    var attributes = new ArrayList<Object>();
    for (int i = 0; i < keysAndValues.length; i += 2) {
      attributes.add(
          PostmanCollection.object(
              "key", keysAndValues[i], "value", keysAndValues[i + 1], "type", "string"));
    }
    return PostmanCollection.object("type", type, type, attributes);
  }
}
