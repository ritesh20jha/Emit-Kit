package dev.emitkit.gen.gosdk;

import dev.emitkit.spec.model.SecurityScheme;
import dev.emitkit.spec.model.SecurityScheme.Kind;
import dev.emitkit.spec.naming.Language;
import dev.emitkit.spec.naming.NameStrategy;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** The {@code With…} credential options: one per scheme the SDK can send, sorted by scheme name. */
final class GoSecurity {

  /** Option names the client file declares by hand. */
  private static final List<String> FIXED_OPTIONS =
      List.of("WithBaseURL", "WithHTTPClient", "WithHeader", "WithRequestEditor");

  /**
   * One credential option. {@code scheme} is the spec's scheme name, {@code option} the function
   * name, {@code signature} its parameter list and {@code text} the Go source of the function.
   */
  record SecurityOption(String scheme, String option, String signature, String text) {}

  /** What a scheme needs from its option: the parameters, the doc sentence and the statements. */
  private record Credential(String signature, String doc, List<String> apply) {}

  private GoSecurity() {}

  /** Options for the schemes that can carry a credential, sorted by scheme name. */
  static List<SecurityOption> options(Map<String, SecurityScheme> schemes, String clientName) {
    NameStrategy go = NameStrategy.forLanguage(Language.GO);
    Set<String> taken = new HashSet<>();
    FIXED_OPTIONS.forEach(name -> taken.add(name.toLowerCase(Locale.ROOT)));
    var out = new ArrayList<SecurityOption>();
    for (SecurityScheme scheme :
        schemes.values().stream().sorted(Comparator.comparing(SecurityScheme::name)).toList()) {
      Optional<Credential> credential = credentialFor(scheme);
      if (credential.isPresent()) {
        String option = claimName(scheme.name(), go, taken);
        out.add(build(option, scheme.name(), clientName, credential.get()));
      }
    }
    return List.copyOf(out);
  }

  /**
   * The option name for a scheme: {@code With} plus its type name. A name already taken, compared
   * case-insensitively, gets {@code Auth}, then {@code Auth2}, {@code Auth3} and so on.
   */
  private static String claimName(String scheme, NameStrategy go, Set<String> taken) {
    String base = "With" + go.type(scheme);
    String name = base;
    int attempt = 0;
    while (taken.contains(name.toLowerCase(Locale.ROOT))) {
      attempt++;
      name = base + "Auth" + (attempt == 1 ? "" : attempt);
    }
    taken.add(name.toLowerCase(Locale.ROOT));
    return name;
  }

  /** The credential for a scheme the SDK can send, or empty for one it cannot. */
  private static Optional<Credential> credentialFor(SecurityScheme scheme) {
    String name = GoClientView.oneLine(scheme.name());
    if (isBearer(scheme)) {
      return Optional.of(
          new Credential(
              "token string",
              "sets the bearer token sent for the " + name + " scheme.",
              List.of("req.Header.Set(\"Authorization\", \"Bearer \"+token)")));
    }
    if (scheme.kind() == Kind.HTTP && "basic".equalsIgnoreCase(scheme.scheme())) {
      return Optional.of(
          new Credential(
              "username, password string",
              "sets the user name and password sent for the " + name + " scheme.",
              List.of("req.SetBasicAuth(username, password)")));
    }
    if (scheme.kind() == Kind.API_KEY && scheme.paramName() != null) {
      String param = GoClientView.oneLine(scheme.paramName());
      String key = GoClientView.goString(scheme.paramName());
      return switch (Objects.toString(scheme.in(), "")) {
        case "header" ->
            Optional.of(
                new Credential(
                    "value string",
                    "sends value in the " + param + " header for the " + name + " scheme.",
                    List.of("req.Header.Set(" + key + ", value)")));
        case "query" ->
            Optional.of(
                new Credential(
                    "value string",
                    "sends value as the " + param + " query parameter for the " + name + " scheme.",
                    List.of(
                        "query := req.URL.Query()",
                        "query.Set(" + key + ", value)",
                        "req.URL.RawQuery = query.Encode()")));
        case "cookie" ->
            Optional.of(
                new Credential(
                    "value string",
                    "sends value as the " + param + " cookie for the " + name + " scheme.",
                    List.of("req.AddCookie(&http.Cookie{Name: " + key + ", Value: value})")));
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
   * The option function. Its statements go in the request function that the option stores in the
   * client's credentials under the scheme name; each one is indented under it.
   */
  private static SecurityOption build(
      String option, String scheme, String client, Credential credential) {
    var text = new StringBuilder();
    text.append("// ").append(option).append(' ').append(credential.doc()).append('\n');
    text.append("func ")
        .append(option)
        .append('(')
        .append(credential.signature())
        .append(") Option {\n");
    text.append("\treturn func(c *").append(client).append(") {\n");
    text.append("\t\tc.credentials[")
        .append(GoClientView.goString(scheme))
        .append("] = func(req *http.Request) {\n");
    for (String statement : credential.apply()) {
      text.append("\t\t\t").append(statement).append('\n');
    }
    text.append("\t\t}\n\t}\n}\n");
    return new SecurityOption(scheme, option, credential.signature(), text.toString());
  }
}
