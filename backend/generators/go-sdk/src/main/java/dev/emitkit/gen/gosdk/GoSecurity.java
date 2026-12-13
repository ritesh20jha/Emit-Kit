package dev.emitkit.gen.gosdk;

import dev.emitkit.spec.model.SecurityScheme;
import dev.emitkit.spec.model.SecurityScheme.Kind;
import dev.emitkit.spec.naming.Language;
import dev.emitkit.spec.naming.NameStrategy;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** The {@code With…} credential options: one per scheme the SDK can send, sorted by scheme name. */
final class GoSecurity {

  /** Option names that the client file declares by hand, so a scheme may not take them. */
  private static final Set<String> FIXED_OPTIONS =
      Set.of("WithBaseURL", "WithHTTPClient", "WithHeader", "WithRequestEditor");

  /**
   * One credential option. {@code scheme} is the spec's scheme name, {@code option} the function
   * name, {@code signature} its parameter list and {@code text} the Go source of the function.
   */
  record SecurityOption(String scheme, String option, String signature, String text) {}

  private GoSecurity() {}

  /** Options for the schemes that can carry a credential, sorted by scheme name. */
  static List<SecurityOption> options(Map<String, SecurityScheme> schemes, String clientName) {
    NameStrategy go = NameStrategy.forLanguage(Language.GO);
    var out = new ArrayList<SecurityOption>();
    for (SecurityScheme scheme :
        schemes.values().stream().sorted(Comparator.comparing(SecurityScheme::name)).toList()) {
      Optional<SecurityOption> option = optionFor(scheme, clientName, go);
      option.ifPresent(out::add);
    }
    return List.copyOf(out);
  }

  private static Optional<SecurityOption> optionFor(
      SecurityScheme scheme, String client, NameStrategy go) {
    String name = scheme.name();
    String option = optionName(name, go);
    if (isBearer(scheme)) {
      return Optional.of(
          option(
              option,
              name,
              client,
              "token string",
              "sets the bearer token sent for the " + name + " scheme.",
              "req.Header.Set(\"Authorization\", \"Bearer \"+token)"));
    }
    if (scheme.kind() == Kind.HTTP && "basic".equalsIgnoreCase(scheme.scheme())) {
      return Optional.of(
          option(
              option,
              name,
              client,
              "username, password string",
              "sets the user name and password sent for the " + name + " scheme.",
              "req.SetBasicAuth(username, password)"));
    }
    if (scheme.kind() == Kind.API_KEY && scheme.paramName() != null) {
      String param = GoClientView.oneLine(scheme.paramName());
      String key = GoClientView.goString(scheme.paramName());
      return switch (Objects.toString(scheme.in(), "")) {
        case "header" ->
            Optional.of(
                option(
                    option,
                    name,
                    client,
                    "value string",
                    "sends value in the " + param + " header for the " + name + " scheme.",
                    "req.Header.Set(" + key + ", value)"));
        case "query" ->
            Optional.of(
                option(
                    option,
                    name,
                    client,
                    "value string",
                    "sends value as the " + param + " query parameter for the " + name + " scheme.",
                    "query := req.URL.Query()",
                    "query.Add(" + key + ", value)",
                    "req.URL.RawQuery = query.Encode()"));
        case "cookie" ->
            Optional.of(
                option(
                    option,
                    name,
                    client,
                    "value string",
                    "sends value as the " + param + " cookie for the " + name + " scheme.",
                    "req.AddCookie(&http.Cookie{Name: " + key + ", Value: value})"));
        default -> Optional.empty();
      };
    }
    return Optional.empty();
  }

  /** OAuth2 and OpenID Connect carry an access token as a bearer, as does an HTTP bearer scheme. */
  private static boolean isBearer(SecurityScheme scheme) {
    return switch (scheme.kind()) {
      case HTTP -> "bearer".equalsIgnoreCase(scheme.scheme());
      case OAUTH2, OPENID_CONNECT -> true;
      case API_KEY -> false;
    };
  }

  /**
   * {@code With} plus the scheme's type name, with {@code Auth} added when a fixed option has it.
   */
  private static String optionName(String scheme, NameStrategy go) {
    String name = "With" + go.type(scheme);
    return FIXED_OPTIONS.contains(name) ? name + "Auth" : name;
  }

  /**
   * The option function. {@code apply} are the statements of the request function that the option
   * stores in the client's credentials under the scheme name; each one is indented under it.
   */
  private static SecurityOption option(
      String option, String scheme, String client, String signature, String doc, String... apply) {
    var text = new StringBuilder();
    text.append("// ").append(option).append(' ').append(doc).append('\n');
    text.append("func ").append(option).append('(').append(signature).append(") Option {\n");
    text.append("\treturn func(c *").append(client).append(") {\n");
    text.append("\t\tc.credentials[")
        .append(GoClientView.goString(scheme))
        .append("] = func(req *http.Request) {\n");
    for (String statement : apply) {
      text.append("\t\t\t").append(statement).append('\n');
    }
    text.append("\t\t}\n\t}\n}\n");
    return new SecurityOption(scheme, option, signature, text.toString());
  }
}
