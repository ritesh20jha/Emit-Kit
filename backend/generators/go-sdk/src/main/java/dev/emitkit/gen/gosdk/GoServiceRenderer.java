package dev.emitkit.gen.gosdk;

import dev.emitkit.gen.gosdk.GoClientView.ServiceField;
import dev.emitkit.gen.gosdk.GoTypeRenderer.Scope;
import dev.emitkit.gen.gosdk.GoTypeRenderer.Shape;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.ArraySchema;
import dev.emitkit.spec.model.EnumSchema;
import dev.emitkit.spec.model.Operation;
import dev.emitkit.spec.model.ParamLocation;
import dev.emitkit.spec.model.Parameter;
import dev.emitkit.spec.model.PrimitiveSchema;
import dev.emitkit.spec.model.PrimitiveType;
import dev.emitkit.spec.model.RequestBody;
import dev.emitkit.spec.model.Response;
import dev.emitkit.spec.model.Schema;
import dev.emitkit.spec.naming.Language;
import dev.emitkit.spec.naming.NameStrategy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The service files of the Go SDK: one {@code {tag}_service.go} per tag, with a struct for the tag
 * and a method per operation. A method takes its path parameters, then its required query, header
 * and cookie parameters, then the body, then an {@code {Op}Options} for the optional parameters.
 * The options types and the inline types the methods use are declared after the methods.
 */
final class GoServiceRenderer {

  private static final String CONTEXT = "context";
  private static final String FMT = "fmt";
  private static final String NET_HTTP = "net/http";
  private static final String NET_URL = "net/url";
  private static final Pattern PLACEHOLDER = Pattern.compile("\\{([^}]+)}");

  /** Characters a URL path keeps as they are, besides letters and digits. */
  private static final String PATH_PUNCTUATION = "-._~!$&'()*+,;=:@/";

  /** Names that a method or the file uses. A parameter with one of them gets a _. */
  private static final Set<String> BODY_NAMES =
      Set.of(
          "ctx",
          "body",
          "opts",
          "s",
          "err",
          "out",
          "r",
          "resp",
          "request",
          "q",
          "h",
          "c",
          "context",
          "fmt",
          "url",
          "http",
          "json",
          "time",
          "string",
          "int64",
          "float64",
          "bool",
          "nil",
          "any",
          "error",
          "len",
          "append",
          "joinValues",
          "formatValue",
          "item");

  /** Header names that OpenAPI says clients ignore. A header parameter with one is not sent. */
  private static final Set<String> IGNORED_HEADERS =
      Set.of("accept", "content-type", "authorization");

  /** One service: its client field and type, the file it is written to, and the file's values. */
  record Service(String field, String type, String fileName, ServiceView view) {}

  /** The values service.go.mustache renders. {@code body} has no trailing newline. */
  record ServiceView(String packageName, List<String> imports, String body) {}

  /**
   * A value in a method: the Go expression that holds it, its Go type, and whether it is a number
   * (a float64 or a number enum, or an array of them), which is formatted without an exponent.
   */
  private record Value(String expr, String type, boolean number) {}

  /**
   * A query, header or cookie parameter that a method sends. {@code guard} is the condition that
   * must hold before an optional parameter is sent, and null for a required one.
   */
  private record Sent(ParamLocation in, String wire, Value value, String guard) {}

  private final ApiModel model;
  private final GoClientView view;
  private final GoTypeRenderer types;
  private final NameStrategy go = NameStrategy.forLanguage(Language.GO);

  /** The types must already declare the models, since they claim the names of the services. */
  GoServiceRenderer(ApiModel model, GoClientView view, GoTypeRenderer types) {
    this.model = model;
    this.view = view;
    this.types = types;
  }

  /**
   * The services, one per tag group, in order of first appearance. Operations whose tags share a Go
   * name ({@code user} and {@code User}) share a service. Call once: it claims names.
   */
  List<Service> services() {
    Map<String, List<Operation>> groups = new LinkedHashMap<>();
    for (Operation op : model.operations()) {
      groups.computeIfAbsent(go.type(op.tag()), key -> new ArrayList<>()).add(op);
    }
    List<Service> out = new ArrayList<>();
    for (var group : groups.entrySet()) {
      out.add(service(group.getKey(), group.getValue()));
    }
    return out;
  }

  /** The client's fields for the services, with the names padded to one width as gofmt aligns. */
  static List<ServiceField> clientFields(List<Service> services) {
    int width = services.stream().mapToInt(s -> GoTypeRenderer.width(s.field())).max().orElse(0);
    return services.stream()
        .map(s ->
            new ServiceField(
                s.field(), s.type(), " ".repeat(width - GoTypeRenderer.width(s.field()) + 1)))
        .toList();
  }

  private Service service(String field, List<Operation> ops) {
    String type = types.claimName(field + "Service", "Service");
    Scope scope = new Scope();
    scope.imports.add(CONTEXT);
    List<String> blocks = new ArrayList<>();
    blocks.add(structText(type, ops));
    Set<String> methodNames = new HashSet<>();
    List<Operation> sorted =
        ops.stream().sorted(Comparator.comparing(Operation::operationId)).toList();
    for (Operation op : sorted) {
      String name = GoTypeRenderer.claimNumbered(go.member(op.operationId()), methodNames);
      blocks.add(method(op, type, name, scope));
    }
    blocks.addAll(scope.declarations);
    String fileName = go.file(ops.get(0).tag()) + "_service.go";
    ServiceView file =
        new ServiceView(
            view.packageName(), List.copyOf(scope.imports), String.join("\n\n", blocks));
    return new Service(field, type, fileName, file);
  }

  private String structText(String type, List<Operation> ops) {
    String tags = ops.stream().map(Operation::tag).distinct().collect(Collectors.joining(", "));
    return "// "
        + type
        + " has the operations tagged "
        + GoTypeRenderer.commentText(tags)
        + ".\n"
        + "type "
        + type
        + " struct {\n\tclient *"
        + view.clientName()
        + "\n}";
  }

  /**
   * The method of one operation. Its options type, and any inline types, are added to the scope's
   * declarations.
   */
  private String method(Operation op, String service, String name, Scope scope) {
    String base = go.type(op.operationId());
    String verb = op.method().toUpperCase(Locale.ROOT);
    List<Parameter> params = params(op);
    List<Parameter> optional =
        params.stream().filter(p -> !p.required() && p.in() != ParamLocation.PATH).toList();
    String optionsType = optional.isEmpty() ? null : types.claimName(base + "Options", "Options");
    Set<String> names = new HashSet<>();
    List<String> args = new ArrayList<>(List.of("ctx context.Context"));
    List<Value> pathValues = new ArrayList<>();
    for (String placeholder : placeholders(op.path())) {
      pathValues.add(positional(declaredPath(op, placeholder), base, names, args, scope));
    }
    List<Sent> sent = new ArrayList<>();
    for (Parameter p : params) {
      if (p.required() && p.in() != ParamLocation.PATH) {
        sent.add(new Sent(p.in(), p.name(), positional(p, base, names, args, scope), null));
      }
    }
    RequestBody body = op.requestBody();
    boolean optionalBody = body != null && !body.required();
    if (body != null) {
      args.add("body " + bodyType(body, base + "Request", scope));
    }
    List<Sent> optionalSent = List.of();
    if (optionsType != null) {
      args.add("opts *" + optionsType);
      optionalSent = optionsStruct(optionsType, name, base, optional, scope);
    }
    Response response = successResponse(op);
    String result =
        response == null ? null : types.goType(response.schema(), base + "Response", scope);

    List<String> lines = new ArrayList<>();
    lines.addAll(containers(params, scope));
    for (Sent s : sent) {
      lines.addAll(indent(guarded(s, scope), 1));
    }
    if (!optionalSent.isEmpty()) {
      lines.add("\tif opts != nil {");
      for (Sent s : optionalSent) {
        lines.addAll(indent(guarded(s, scope), 2));
      }
      lines.add("\t}");
    }
    List<String[]> rows = requestRows(op, verb, pathValues, params, body, scope);
    List<String> request = literal(rows);
    if (optionalBody) {
      lines.addAll(call("r := ", request, ""));
      lines.addAll(List.of("\tif body != nil {", "\t\tr.body = body", "\t}"));
      request = List.of("r");
    }
    if (result == null) {
      lines.addAll(call("return s.client.do(ctx, ", request, ", nil)"));
    } else {
      lines.add("\tvar out " + result);
      lines.addAll(call("err := s.client.do(ctx, ", request, ", &out)"));
      lines.add("\treturn out, err");
    }
    String results = result == null ? "error" : "(" + result + ", error)";
    String signature =
        "func (s *"
            + service
            + ") "
            + name
            + "("
            + String.join(", ", args)
            + ") "
            + results
            + " {\n";
    return doc(op, name, verb) + signature + String.join("\n", lines) + "\n}";
  }

  /** The rows of the request literal, in the order gofmt aligns them. */
  private List<String[]> requestRows(
      Operation op,
      String verb,
      List<Value> pathValues,
      List<Parameter> params,
      RequestBody body,
      Scope scope) {
    List<String> pathTexts = pathValues.stream().map(v -> pathText(v, scope)).toList();
    List<String[]> rows = new ArrayList<>();
    rows.add(new String[] {"method:", GoClientView.goString(verb) + ","});
    rows.add(new String[] {"path:", pathExpression(op.path(), pathTexts) + ","});
    if (has(params, ParamLocation.QUERY)) {
      rows.add(new String[] {"query:", "q,"});
    }
    if (has(params, ParamLocation.HEADER)) {
      rows.add(new String[] {"header:", "h,"});
    }
    if (has(params, ParamLocation.COOKIE)) {
      rows.add(new String[] {"cookies:", "c,"});
    }
    if (!op.securityRequirements().isEmpty()) {
      rows.add(new String[] {"security:", securityLiteral(op.securityRequirements()) + ","});
    }
    if (body != null && body.required()) {
      rows.add(new String[] {"body:", "body,"});
    }
    return rows;
  }

  /** The declarations of the query, header and cookie containers that the method fills. */
  private static List<String> containers(List<Parameter> params, Scope scope) {
    List<String> lines = new ArrayList<>();
    if (has(params, ParamLocation.QUERY)) {
      lines.add("\tq := url.Values{}");
      scope.imports.add(NET_URL);
    }
    if (has(params, ParamLocation.HEADER)) {
      lines.add("\th := http.Header{}");
      scope.imports.add(NET_HTTP);
    }
    if (has(params, ParamLocation.COOKIE)) {
      lines.add("\tvar c []*http.Cookie");
      scope.imports.add(NET_HTTP);
    }
    return lines;
  }

  /** The doc comment of a method: its summary, or a sentence naming its verb and path. */
  private static String doc(Operation op, String name, String verb) {
    String summary = op.summary() == null ? "" : GoTypeRenderer.commentText(op.summary());
    String text =
        summary.isEmpty() ? name + " sends " + verb + " " + op.path() + "." : name + ": " + summary;
    return "// " + GoTypeRenderer.commentText(text) + "\n";
  }

  /** Adds a positional parameter to the signature, and returns the value the method holds. */
  private Value positional(
      Parameter p, String base, Set<String> names, List<String> args, Scope scope) {
    String name = paramName(p.name(), names);
    String type = valueType(p.schema(), base + go.type(p.name()), scope);
    args.add(name + " " + type);
    return new Value(name, type, numeric(p.schema()));
  }

  /**
   * Declares {@code optionsType} with one field per optional parameter, and returns the statements
   * that send them. A scalar field is a pointer; an array is a value that is sent when it has
   * items.
   */
  private List<Sent> optionsStruct(
      String optionsType, String method, String base, List<Parameter> optional, Scope scope) {
    Set<String> fields = new HashSet<>();
    List<String[]> rows = new ArrayList<>();
    List<Sent> sent = new ArrayList<>();
    for (Parameter p : optional) {
      String field = GoTypeRenderer.claimNumbered(go.member(p.name()), fields);
      String valueType = valueType(p.schema(), base + go.type(p.name()), scope);
      boolean array = valueType.startsWith("[]");
      rows.add(new String[] {field, array ? valueType : "*" + valueType});
      String expr = (array ? "opts." : "*opts.") + field;
      String guard = array ? "len(opts." + field + ") > 0" : "opts." + field + " != nil";
      Value value = new Value(expr, valueType, numeric(p.schema()));
      sent.add(new Sent(p.in(), p.name(), value, guard));
    }
    scope.declarations.add(
        "// "
            + optionsType
            + " holds the optional parameters of "
            + method
            + ".\ntype "
            + optionsType
            + " struct {\n"
            + GoTypeRenderer.indented(GoTypeRenderer.align(rows))
            + "\n}");
    return sent;
  }

  private String bodyType(RequestBody body, String hint, Scope scope) {
    return body.required()
        ? types.goType(body.schema(), hint, scope)
        : types.fieldType(body.schema(), false, hint, scope, false);
  }

  /**
   * The Go type of a parameter value: a scalar, an enum or an array of those. Any other schema is a
   * string, which the caller serialises.
   */
  private String valueType(Schema schema, String hint, Scope scope) {
    if (types.resolve(schema) instanceof ArraySchema array && isElement(array.items())) {
      return "[]" + element(array.items(), hint, scope);
    }
    return isElement(schema) ? element(schema, hint, scope) : "string";
  }

  /**
   * Whether a parameter, or each item of an array parameter, is a number: float64 or a number enum.
   */
  private boolean numeric(Schema schema) {
    Schema resolved = types.resolve(schema);
    Schema element = resolved instanceof ArraySchema array ? array.items() : resolved;
    return switch (types.resolve(element)) {
      case PrimitiveSchema p -> p.type() == PrimitiveType.NUMBER;
      case EnumSchema e -> e.type() == PrimitiveType.NUMBER;
      default -> false;
    };
  }

  private boolean isElement(Schema schema) {
    Shape shape = types.shape(schema);
    return shape == Shape.SCALAR || shape == Shape.ENUM;
  }

  /** A scalar as its Go type, which a date or date-time is a string of; an enum as its type. */
  private String element(Schema schema, String hint, Scope scope) {
    if (types.resolve(schema) instanceof PrimitiveSchema p) {
      return switch (p.type()) {
        case STRING -> "string";
        case INTEGER -> "int64";
        case NUMBER -> "float64";
        case BOOLEAN -> "bool";
      };
    }
    return types.goType(schema, hint, scope);
  }

  /**
   * A Go parameter name: the lower-camel form of the member name, with a _ when it is a keyword or
   * a name the method uses, and a number when another parameter has it.
   */
  private String paramName(String raw, Set<String> names) {
    String member = go.member(raw);
    String lower = Character.toLowerCase(member.charAt(0)) + member.substring(1);
    boolean reserved = go.isReserved(lower) || BODY_NAMES.contains(lower);
    return GoTypeRenderer.claimNumbered(reserved ? lower + "_" : lower, names);
  }

  /** The statements that send one parameter, at depth zero. */
  private static List<String> send(Sent sent, Scope scope) {
    String key = GoClientView.goString(sent.wire());
    Value value = sent.value();
    boolean array = value.type().startsWith("[]");
    String element = array ? value.type().substring(2) : value.type();
    if (array && sent.in() == ParamLocation.QUERY) {
      return List.of(
          "for _, item := range " + value.expr() + " {",
          "\tq.Add(" + key + ", " + valueText("item", element, value.number(), scope) + ")",
          "}");
    }
    if (array && sent.in() == ParamLocation.HEADER) {
      return List.of(
          "for _, item := range " + value.expr() + " {",
          "\th.Add(" + key + ", " + valueText("item", element, value.number(), scope) + ")",
          "}");
    }
    if (array) {
      return List.of(cookie(key, "joinValues(" + value.expr() + ")"));
    }
    String text = valueText(value.expr(), element, value.number(), scope);
    return List.of(
        switch (sent.in()) {
          case QUERY -> "q.Set(" + key + ", " + text + ")";
          case HEADER -> "h.Set(" + key + ", " + text + ")";
          default -> cookie(key, text);
        });
  }

  private static String cookie(String key, String value) {
    return "c = append(c, &http.Cookie{Name: " + key + ", Value: " + value + "})";
  }

  /** The statements of {@link #send}, inside the guard of an optional parameter when it has one. */
  private static List<String> guarded(Sent sent, Scope scope) {
    List<String> lines = send(sent, scope);
    if (sent.guard() == null) {
      return lines;
    }
    List<String> out = new ArrayList<>(List.of("if " + sent.guard() + " {"));
    out.addAll(indent(lines, 1));
    out.add("}");
    return out;
  }

  /**
   * The value as text: a string as it is, a number through formatValue, which writes a float
   * without an exponent (S3), and anything else through fmt.Sprint.
   */
  private static String valueText(String expr, String type, boolean number, Scope scope) {
    if ("string".equals(type)) {
      return expr;
    }
    if (number) {
      return "formatValue(" + expr + ")";
    }
    scope.imports.add(FMT);
    return "fmt.Sprint(" + expr + ")";
  }

  /** A path value, escaped for the path: an array is joined with commas first. */
  private static String pathText(Value value, Scope scope) {
    scope.imports.add(NET_URL);
    if (value.type().startsWith("[]")) {
      return "url.PathEscape(joinValues(" + value.expr() + "))";
    }
    String text = valueText(value.expr(), value.type(), value.number(), scope);
    return "url.PathEscape(" + text + ")";
  }

  /** The path as a Go expression: literal text, and each placeholder's value in path order. */
  private static String pathExpression(String path, List<String> values) {
    Matcher matcher = PLACEHOLDER.matcher(path);
    List<String> parts = new ArrayList<>();
    int from = 0;
    int index = 0;
    while (matcher.find()) {
      addLiteral(parts, path.substring(from, matcher.start()));
      parts.add(values.get(index++));
      from = matcher.end();
    }
    addLiteral(parts, path.substring(from));
    return String.join(" + ", parts);
  }

  private static void addLiteral(List<String> parts, String text) {
    String escaped = escapePath(text);
    if (!escaped.isEmpty()) {
      parts.add(GoClientView.goString(escaped));
    }
  }

  /**
   * Percent-encodes literal path text: the UTF-8 bytes that a URL path does not keep, and each %
   * that does not begin an escape. Without this, net/url would encode a space or an accent and lose
   * the escape of a value that holds a slash.
   */
  private static String escapePath(String text) {
    byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < bytes.length; i++) {
      int b = bytes[i] & 0xFF;
      if (b == '%' && i + 2 < bytes.length && isHex(bytes[i + 1]) && isHex(bytes[i + 2])) {
        out.append('%');
      } else if (isPathCharacter(b)) {
        out.append((char) b);
      } else {
        out.append(String.format("%%%02X", b));
      }
    }
    return out.toString();
  }

  private static boolean isPathCharacter(int b) {
    boolean alphanumeric =
        (b >= 'a' && b <= 'z') || (b >= 'A' && b <= 'Z') || (b >= '0' && b <= '9');
    return alphanumeric || PATH_PUNCTUATION.indexOf(b) >= 0;
  }

  private static boolean isHex(byte b) {
    return Character.digit(b & 0xFF, 16) >= 0;
  }

  /** The security literal: one inner list per alternative, each a list of scheme names. */
  private static String securityLiteral(List<List<String>> alternatives) {
    return alternatives.stream()
        .map(alternative ->
            alternative.stream()
                .map(GoClientView::goString)
                .collect(Collectors.joining(", ", "{", "}")))
        .collect(Collectors.joining(", ", "[][]string{", "}"));
  }

  /** The request literal, as lines at depth one: its opening line, its rows, and its brace. */
  private static List<String> literal(List<String[]> rows) {
    List<String> out = new ArrayList<>(List.of("request{"));
    for (String row : GoTypeRenderer.align(rows)) {
      out.add("\t\t" + row);
    }
    out.add("\t}");
    return out;
  }

  /**
   * A statement that calls the client with {@code request}, from {@code prefix} to {@code suffix}.
   */
  private static List<String> call(String prefix, List<String> request, String suffix) {
    List<String> out = new ArrayList<>(request);
    int last = out.size() - 1;
    out.set(0, "\t" + prefix + out.get(0));
    out.set(last, out.get(last) + suffix);
    return out;
  }

  private static List<String> indent(List<String> lines, int depth) {
    String tabs = "\t".repeat(depth);
    return lines.stream().map(line -> tabs + line).toList();
  }

  /** The parameters that are sent. Header parameters that clients ignore are dropped. */
  private static List<Parameter> params(Operation op) {
    Set<String> seen = new HashSet<>();
    List<Parameter> out = new ArrayList<>();
    for (Parameter p : op.parameters()) {
      boolean ignored =
          p.in() == ParamLocation.HEADER
              && IGNORED_HEADERS.contains(p.name().toLowerCase(Locale.ROOT));
      if (!ignored && seen.add(p.in() + " " + p.name())) {
        out.add(p);
      }
    }
    return out;
  }

  /** The path parameter that a placeholder names. An undeclared placeholder is an error. */
  private static Parameter declaredPath(Operation op, String placeholder) {
    return params(op).stream()
        .filter(p -> p.in() == ParamLocation.PATH && p.name().equals(placeholder))
        .findFirst()
        .orElseThrow(() ->
            new IllegalArgumentException(
                "path parameter " + placeholder + " of " + op.path() + " is not declared"));
  }

  private static List<String> placeholders(String path) {
    List<String> names = new ArrayList<>();
    Matcher matcher = PLACEHOLDER.matcher(path);
    while (matcher.find()) {
      names.add(matcher.group(1));
    }
    return names;
  }

  /** The first 2xx response that has a schema, or null. */
  private static Response successResponse(Operation op) {
    return op.responses().values().stream()
        .filter(r -> r.status().startsWith("2") && r.schema() != null)
        .findFirst()
        .orElse(null);
  }

  private static boolean has(List<Parameter> params, ParamLocation in) {
    return params.stream().anyMatch(p -> p.in() == in);
  }
}
