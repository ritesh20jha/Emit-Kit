package dev.emitkit.gen.postman;

import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.Operation;
import dev.emitkit.spec.model.ParamLocation;
import dev.emitkit.spec.model.SecurityScheme;
import dev.emitkit.spec.model.SecurityScheme.Kind;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Maps security schemes to Postman auth and to environment variables. A Postman request holds one
 * auth, so only the first scheme of an operation's first alternative sets it. Every further api key
 * of that alternative is sent too, in the header, query or cookie it names; other further schemes
 * send nothing. The environment lists every declared scheme, used or not, and never a secret value.
 */
final class PostmanAuth {

  private static final String NOAUTH = "noauth";
  private static final String HEADER = "header";
  private static final String QUERY = "query";
  private static final String COOKIE = "cookie";

  /** An api key a request sends: its location (header, query or cookie), name and value. */
  record ApiKey(String location, String name, String value) {}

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
   * The Cookie entries of the api keys the request sends in cookies, in order: the authenticating
   * one when it is a cookie key, then the further ones, each as {@code name={{scheme}}}.
   */
  List<String> cookieEntries(Operation op) {
    return sentApiKeys(op).stream()
        .filter(key -> COOKIE.equals(key.location()))
        .map(key -> key.name() + "=" + key.value())
        .toList();
  }

  /**
   * The further api keys the request sends in one location, in order. They go beside the auth
   * block, so the caller places them; the authenticating key is never among them.
   */
  List<ApiKey> extraApiKeys(Operation op, ParamLocation location) {
    String where = locationName(location);
    return furtherApiKeys(op).stream().filter(key -> key.location().equals(where)).toList();
  }

  /**
   * Whether the request sends an api key at this location with this name. Header names match
   * case-insensitively; query and cookie names match exactly.
   */
  boolean sendsApiKey(Operation op, ParamLocation location, String name) {
    String where = locationName(location);
    for (ApiKey key : sentApiKeys(op)) {
      if (key.location().equals(where) && namesMatch(where, key.name(), name)) {
        return true;
      }
    }
    return false;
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

  /** The first alternative of the operation's requirements; empty when it needs no credentials. */
  private static List<String> firstAlternative(Operation op) {
    if (op.security().isEmpty() || op.securityRequirements().isEmpty()) {
      return List.of();
    }
    return op.securityRequirements().getFirst();
  }

  /**
   * The scheme that authenticates the request: the first scheme of the first alternative. Null when
   * the operation needs no credentials, the alternative is empty, or the scheme is not declared.
   */
  private @Nullable SecurityScheme authScheme(Operation op) {
    List<String> alternative = firstAlternative(op);
    return alternative.isEmpty() ? null : schemes.get(alternative.getFirst());
  }

  /**
   * Every api key the request sends: the authenticating one when it is one, then the further ones.
   */
  private List<ApiKey> sentApiKeys(Operation op) {
    var keys = new ArrayList<ApiKey>();
    @Nullable SecurityScheme scheme = authScheme(op);
    @Nullable ApiKey authKey = scheme == null ? null : usableApiKey(scheme);
    if (authKey != null) {
      keys.add(authKey);
    }
    keys.addAll(furtherApiKeys(op));
    return keys;
  }

  /**
   * The usable api keys among the further schemes of the first alternative, in order. Undeclared
   * names, and schemes that are not api keys, send nothing.
   */
  private List<ApiKey> furtherApiKeys(Operation op) {
    var keys = new ArrayList<ApiKey>();
    for (String name : firstAlternative(op).stream().skip(1).toList()) {
      @Nullable SecurityScheme scheme = schemes.get(name);
      @Nullable ApiKey key = scheme == null ? null : usableApiKey(scheme);
      if (key != null) {
        keys.add(key);
      }
    }
    return keys;
  }

  /**
   * The api key a scheme sends, or null unless it is an api key with a usable location and name.
   */
  private static @Nullable ApiKey usableApiKey(SecurityScheme scheme) {
    @Nullable String location = apiKeyLocation(scheme);
    @Nullable String name = scheme.paramName();
    if (location == null || name == null) {
      return null;
    }
    return new ApiKey(location, name, variable(scheme.name()));
  }

  /** The location name a parameter location goes by in an api key: header, query or cookie. */
  private static String locationName(ParamLocation location) {
    return location.name().toLowerCase(Locale.ROOT);
  }

  private static boolean namesMatch(String where, String keyName, String paramName) {
    return HEADER.equals(where) ? keyName.equalsIgnoreCase(paramName) : keyName.equals(paramName);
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
      case HEADER, QUERY, COOKIE -> in;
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
