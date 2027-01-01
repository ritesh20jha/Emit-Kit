package dev.emitkit.gen.javasdk;

import dev.emitkit.gen.core.FileKind;
import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.Templates;
import dev.emitkit.spec.model.AllOfSchema;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.ArraySchema;
import dev.emitkit.spec.model.EnumSchema;
import dev.emitkit.spec.model.ObjectSchema;
import dev.emitkit.spec.model.OneOfSchema;
import dev.emitkit.spec.model.Operation;
import dev.emitkit.spec.model.ParamLocation;
import dev.emitkit.spec.model.PrimitiveSchema;
import dev.emitkit.spec.model.PrimitiveType;
import dev.emitkit.spec.model.RefSchema;
import dev.emitkit.spec.model.Response;
import dev.emitkit.spec.model.Schema;
import dev.emitkit.spec.model.SecurityScheme;
import dev.emitkit.spec.model.SecurityScheme.Kind;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * The JUnit tests of the Java SDK, emitted when generateTests is on. Each resource gets a test
 * class that calls every operation through a fake HttpClient and checks the request it sent.
 */
public final class JavaTests {

  /** JUnit BOM version. GEN-29 vendors junit-jupiter 5.13.4 and the 1.13.4 console launcher. */
  public static final String JUNIT = "5.13.4";

  private static final int MAX_LINE = 100;
  private static final String TOKEN = "test-token";
  private static final Pattern IDENTIFIER = Pattern.compile("(?<![\\w.])[A-Za-z_][A-Za-z0-9_]*");

  /** A test class: its package and imports, the client it builds, its resource and its tests. */
  record TestClassView(
      String packageName,
      String imports,
      String className,
      String resource,
      List<TestView> tests) {}

  /** One test method: the fake response, the builder's credential, the call and its checks. */
  record TestView(
      String testName,
      int status,
      String responseLiteral,
      String credentials,
      String call,
      List<JavaClientView.Literal> assertions) {}

  /** The credential an operation's test sends: its builder call, and the header it arrives as. */
  private record Credential(String builderCall, String header, String value) {}

  private JavaTests() {}

  /**
   * The fake HttpClient and one test class per resource group, under the SDK's src/test tree. A
   * group with no call gets no class, and with no test class there are no tests at all, so nothing
   * is emitted: the JUnit console fails when it finds no test.
   */
  static List<GeneratedFile> files(
      ApiModel model, JavaClientView view, Templates templates, String sdkRoot) {
    JavaTypeRenderer types = new JavaTypeRenderer(model, view.packageName());
    String dir = sdkRoot + "src/test/java/" + view.packagePath() + "/";
    List<GeneratedFile> classes = new ArrayList<>();
    for (JavaResourceRenderer.Group group : JavaResourceRenderer.groups(model)) {
      List<JavaResourceRenderer.Call> calls =
          JavaResourceRenderer.calls(group, types, view, model.securitySchemes());
      if (calls.isEmpty()) {
        continue;
      }
      List<TestView> tests =
          calls.stream().map(call -> test(types, group, call, model.securitySchemes())).toList();
      String imports = JavaTypeRenderer.importBlock(imports(types, view, group, calls));
      TestClassView context =
          new TestClassView(
              view.packageName(), imports, view.className(), group.className(), tests);
      classes.add(
          new GeneratedFile(
              dir + group.className() + "Test.java",
              templates.render("ResourceTest.java", context),
              FileKind.GENERATED));
    }
    if (classes.isEmpty()) {
      return List.of();
    }
    List<GeneratedFile> files = new ArrayList<>();
    files.add(
        new GeneratedFile(
            dir + "FakeHttpClient.java",
            templates.render("FakeHttpClient.java", view),
            FileKind.GENERATED));
    files.addAll(classes);
    return List.copyOf(files);
  }

  /** The test for one operation: its fake response, credential, call and checks. */
  private static TestView test(
      JavaTypeRenderer types,
      JavaResourceRenderer.Group group,
      JavaResourceRenderer.Call call,
      Map<String, SecurityScheme> schemes) {
    Operation op = call.op();
    String bodyArg =
        op.requestBody() == null
            ? null
            : example(types, op.requestBody().schema(), Mode.ARGUMENT, new HashSet<>());
    String bodyWire =
        op.requestBody() == null
            ? null
            : example(types, op.requestBody().schema(), Mode.WIRE, new HashSet<>());
    Response ok = JavaResourceRenderer.successResponse(op);
    int status = 204;
    String responseJson = "";
    if (ok != null) {
      status = ok.status().matches("\\d+") ? Integer.parseInt(ok.status()) : 200;
      responseJson = example(types, ok.schema(), Mode.WIRE, new HashSet<>());
    }

    Set<String> reserved = reserved(group);
    List<String> exprs = new ArrayList<>();
    for (JavaResourceRenderer.Arg arg : call.args()) {
      String json = argJson(types, arg, bodyArg);
      exprs.add(
          "ex("
              + JavaClientView.quote(json)
              + ", new TypeReference<"
              + typeText(types, arg.javaType(), reserved)
              + ">() {})");
    }
    String accessor = JavaClientView.accessorName(group.member());
    String invocation = statement("client." + accessor + "()." + call.method(), exprs);

    Credential credential = credential(op, schemes);
    String method = call.method();
    return new TestView(
        method.endsWith("_") ? method.substring(0, method.length() - 1) : method,
        status,
        JavaClientView.quote(responseJson),
        credential == null ? "" : credential.builderCall(),
        invocation,
        checks(types, call, bodyWire, credential));
  }

  /** The assertions on the request one operation sent, in the order the addendum gives. */
  private static List<JavaClientView.Literal> checks(
      JavaTypeRenderer types,
      JavaResourceRenderer.Call call,
      @Nullable String bodyWire,
      @Nullable Credential credential) {
    Operation op = call.op();
    List<JavaClientView.Literal> checks = new ArrayList<>();
    checks.add(
        check(
            "assertEquals",
            JavaClientView.quote(op.method().toUpperCase(Locale.ROOT)),
            "request.method()"));

    String path = expandedPath(types, op, sentParams(call));
    if (path != null) {
      checks.add(check("assertEquals", JavaClientView.quote(path), "request.uri().getRawPath()"));
    }

    List<JavaResourceRenderer.Arg> query = sentParams(call, ParamLocation.QUERY);
    if (query.isEmpty()) {
      checks.add(check("assertNull", "request.uri().getRawQuery()"));
    }
    String queryText =
        "("
            + JavaClientView.quote("&")
            + " + request.uri().getRawQuery() + "
            + JavaClientView.quote("&")
            + ")";
    for (JavaResourceRenderer.Arg arg : query) {
      String wire = wire(types, arg.param().schema());
      if (wire != null) {
        String pair = "&" + formEncode(arg.param().name()) + "=" + formEncode(wire) + "&";
        checks.add(
            check("assertTrue", queryText + ".contains(" + JavaClientView.quote(pair) + ")"));
      }
    }

    for (JavaResourceRenderer.Arg arg : sentParams(call, ParamLocation.HEADER)) {
      String name = arg.param().name();
      String wire = wire(types, arg.param().schema());
      boolean credentialHeader = credential != null && credential.header().equalsIgnoreCase(name);
      if (wire != null && !credentialHeader) {
        checks.add(
            check(
                "assertEquals",
                JavaClientView.quote(wire),
                "request.headers().firstValue(" + JavaClientView.quote(name) + ").orElse(null)"));
      }
    }

    String cookieText =
        "("
            + JavaClientView.quote("; ")
            + " + request.headers().firstValue(\"Cookie\").orElse(\"\") + "
            + JavaClientView.quote("; ")
            + ")";
    for (JavaResourceRenderer.Arg arg : sentParams(call, ParamLocation.COOKIE)) {
      String wire = wire(types, arg.param().schema());
      if (wire != null) {
        String pair = "; " + arg.param().name() + "=" + segmentEncode(wire) + "; ";
        checks.add(
            check("assertTrue", cookieText + ".contains(" + JavaClientView.quote(pair) + ")"));
      }
    }

    if (credential == null) {
      checks.add(check("assertTrue", "request.headers().firstValue(\"Authorization\").isEmpty()"));
    } else {
      checks.add(
          check(
              "assertEquals",
              JavaClientView.quote(credential.value()),
              "request.headers().firstValue("
                  + JavaClientView.quote(credential.header())
                  + ").orElse(null)"));
    }

    if (op.requestBody() == null) {
      checks.add(check("assertEquals", "\"\"", "FakeHttpClient.bodyOf(request)"));
    } else {
      checks.add(
          check(
              "assertEquals",
              "\"application/json\"",
              "request.headers().firstValue(\"Content-Type\").orElse(null)"));
      checks.add(
          check(
              "assertEquals",
              "MAPPER.readTree(" + JavaClientView.quote(Objects.requireNonNull(bodyWire)) + ")",
              "MAPPER.readTree(FakeHttpClient.bodyOf(request))"));
    }
    return checks;
  }

  /**
   * The path as the client sends it: each literal piece percent-encoded as {@link
   * PathEncoding#encodeLiteral} does, and each path parameter's wire value percent-encoded in
   * place. Null when one of the parameters is not assertable.
   */
  private static @Nullable String expandedPath(
      JavaTypeRenderer types, Operation op, List<JavaResourceRenderer.Arg> params) {
    String template = op.path();
    Matcher placeholder = Pattern.compile("\\{([^}]+)}").matcher(template);
    StringBuilder path = new StringBuilder();
    int from = 0;
    while (placeholder.find()) {
      path.append(PathEncoding.encodeLiteral(template.substring(from, placeholder.start())));
      from = placeholder.end();
      Optional<JavaResourceRenderer.Arg> arg = pathParam(params, placeholder.group(1));
      if (arg.isEmpty()) {
        path.append(placeholder.group());
        continue;
      }
      String wire = wire(types, arg.get().param().schema());
      if (wire == null) {
        return null;
      }
      path.append(segmentEncode(wire));
    }
    path.append(PathEncoding.encodeLiteral(template.substring(from)));
    return path.toString();
  }

  private static Optional<JavaResourceRenderer.Arg> pathParam(
      List<JavaResourceRenderer.Arg> params, String name) {
    return params.stream()
        .filter(arg -> arg.param().in() == ParamLocation.PATH && arg.param().name().equals(name))
        .findFirst();
  }

  /** The example JSON an argument is built from, in argument mode. */
  private static String argJson(
      JavaTypeRenderer types, JavaResourceRenderer.Arg arg, @Nullable String bodyArg) {
    return switch (arg.kind()) {
      case PARAM -> example(types, arg.param().schema(), Mode.ARGUMENT, new HashSet<>());
      case BODY -> Objects.requireNonNull(bodyArg);
      case OPTIONS ->
          arg.components().stream()
              .map(c ->
                  jsonString(c.name())
                      + ":"
                      + example(types, c.param().schema(), Mode.ARGUMENT, new HashSet<>()))
              .collect(Collectors.joining(",", "{", "}"));
    };
  }

  /** The credential an operation's test sends: one scheme, which the client can send. */
  private static @Nullable Credential credential(
      Operation op, Map<String, SecurityScheme> schemes) {
    if (op.securityRequirements().size() != 1 || op.securityRequirements().get(0).size() != 1) {
      return null;
    }
    SecurityScheme scheme = schemes.get(op.securityRequirements().get(0).get(0));
    if (scheme == null) {
      return null;
    }
    if (JavaClientView.isBearerScheme(scheme)) {
      return new Credential(".bearerToken(\"" + TOKEN + "\")", "Authorization", "Bearer " + TOKEN);
    }
    if (scheme.kind() == Kind.HTTP && "basic".equalsIgnoreCase(scheme.scheme())) {
      return new Credential(".basic(\"u\", \"p\")", "Authorization", "Basic dTpw");
    }
    if (JavaClientView.isSendableApiKey(scheme) && "header".equals(scheme.in())) {
      return new Credential(".apiKey(\"test-key\")", scheme.paramName(), "test-key");
    }
    return null;
  }

  /**
   * The imports of a test class: its resource, the Jackson and JUnit types it uses, and each model
   * or collection type that a top-level argument names. Options components are JSON only, so they
   * name no import.
   */
  private static Set<String> imports(
      JavaTypeRenderer types,
      JavaClientView view,
      JavaResourceRenderer.Group group,
      List<JavaResourceRenderer.Call> calls) {
    Set<String> imports =
        new TreeSet<>(
            List.of(
                "com.fasterxml.jackson.core.JsonProcessingException",
                "com.fasterxml.jackson.core.type.TypeReference",
                "com.fasterxml.jackson.databind.ObjectMapper",
                "java.net.http.HttpRequest",
                "org.junit.jupiter.api.Test",
                view.packageName() + ".resources." + group.className()));
    Set<String> named = types.namedTypes();
    Set<String> reserved = reserved(group);
    List<String> javaTypes =
        calls.stream()
            .flatMap(call -> call.args().stream())
            .map(JavaResourceRenderer.Arg::javaType)
            .toList();
    for (String javaType : javaTypes) {
      Matcher token = IDENTIFIER.matcher(javaType);
      while (token.find()) {
        String name = token.group();
        switch (name) {
          case "List" -> imports.add("java.util.List");
          case "Map" -> imports.add("java.util.Map");
          case "JsonNode" -> imports.add("com.fasterxml.jackson.databind.JsonNode");
          default -> {
            if (named.contains(name) && !reserved.contains(name)) {
              imports.add(types.modelPackage() + "." + name);
            }
          }
        }
      }
    }
    return imports;
  }

  /**
   * The simple names the test file uses itself. A model with one of these names is written fully
   * qualified in the test, never imported, or it would clash with the name the test file uses.
   */
  private static Set<String> reserved(JavaResourceRenderer.Group group) {
    return Set.of(
        "Test",
        "ObjectMapper",
        "HttpRequest",
        "TypeReference",
        "JsonProcessingException",
        "FakeHttpClient",
        group.className() + "Test");
  }

  /**
   * The Java type an argument takes in its type reference: a primitive boxed, and each reserved
   * model name written with its model package.
   */
  private static String typeText(JavaTypeRenderer types, String javaType, Set<String> reserved) {
    Set<String> named = types.namedTypes();
    Matcher token = IDENTIFIER.matcher(boxed(javaType));
    StringBuilder text = new StringBuilder();
    while (token.find()) {
      String name = token.group();
      String written =
          named.contains(name) && reserved.contains(name)
              ? types.modelPackage() + "." + name
              : name;
      token.appendReplacement(text, Matcher.quoteReplacement(written));
    }
    token.appendTail(text);
    return text.toString();
  }

  /** The Java type of a boxed primitive argument, as a type reference needs it. */
  private static String boxed(String javaType) {
    return switch (javaType) {
      case "long" -> "Long";
      case "int" -> "Integer";
      case "double" -> "Double";
      case "float" -> "Float";
      case "boolean" -> "Boolean";
      default -> javaType;
    };
  }

  /** A check statement: the assertion's own text at four spaces. */
  private static JavaClientView.Literal check(String callee, String... args) {
    return new JavaClientView.Literal(statement(callee, List.of(args)));
  }

  /** A call at four spaces. Past the line limit, each argument goes on its own line at eight. */
  private static String statement(String callee, List<String> args) {
    String inline = "    " + callee + "(" + String.join(", ", args) + ");";
    if (inline.length() <= MAX_LINE) {
      return inline;
    }
    String wrapped = args.stream().map(a -> "        " + a).collect(Collectors.joining(",\n"));
    return "    " + callee + "(\n" + wrapped + ");";
  }

  /** An argument, followed by the components of its options record when it has them. */
  private static Stream<JavaResourceRenderer.Arg> withComponents(JavaResourceRenderer.Arg arg) {
    return Stream.concat(Stream.of(arg), arg.components().stream());
  }

  /** The parameters an operation sends, the components of its options record included. */
  private static List<JavaResourceRenderer.Arg> sentParams(JavaResourceRenderer.Call call) {
    return call.args().stream()
        .flatMap(JavaTests::withComponents)
        .filter(arg -> arg.kind() == JavaResourceRenderer.Arg.Kind.PARAM)
        .toList();
  }

  private static List<JavaResourceRenderer.Arg> sentParams(
      JavaResourceRenderer.Call call, ParamLocation in) {
    return sentParams(call).stream().filter(arg -> arg.param().in() == in).toList();
  }

  /** The text a value takes on the wire, before URL encoding, or null when it is not assertable. */
  private static @Nullable String wire(JavaTypeRenderer types, Schema schema) {
    return switch (resolve(types, schema)) {
      case PrimitiveSchema p -> sampleText(p);
      case EnumSchema e -> e.values().isEmpty() ? null : enumText(e);
      case ArraySchema a -> isScalar(types, a.items()) ? wire(types, a.items()) : null;
      default -> null;
    };
  }

  /** Whether a schema is a primitive or an enum, once references are resolved. */
  private static boolean isScalar(JavaTypeRenderer types, Schema schema) {
    Schema resolved = resolve(types, schema);
    return resolved instanceof PrimitiveSchema || resolved instanceof EnumSchema;
  }

  /** The schema that a chain of references names. */
  private static Schema resolve(JavaTypeRenderer types, Schema schema) {
    Schema resolved = schema;
    while (resolved instanceof RefSchema r) {
      resolved = types.target(r.name());
    }
    return resolved;
  }

  /**
   * Which JSON an example is written as: {@code ARGUMENT} is the JSON a test passes to the SDK's
   * mapper, {@code WIRE} is the JSON the SDK writes or a server sends.
   */
  private enum Mode {
    ARGUMENT,
    WIRE
  }

  /**
   * The compact JSON of an example value of {@code schema}, in {@code mode}. {@code expanding}
   * holds the references being expanded on the current path, which a cycle stops at.
   */
  private static String example(
      JavaTypeRenderer types, Schema schema, Mode mode, Set<String> expanding) {
    return switch (schema) {
      case RefSchema r -> referenced(types, r.name(), mode, expanding);
      case PrimitiveSchema p ->
          p.type() == PrimitiveType.STRING ? jsonString(sampleText(p)) : sampleText(p);
      case EnumSchema e -> e.values().isEmpty() ? "null" : enumJson(e, mode);
      case ArraySchema a -> "[" + example(types, a.items(), mode, expanding) + "]";
      case ObjectSchema o -> object(types, o, mode, expanding, null, null);
      case AllOfSchema a -> object(types, a, mode, expanding, null, null);
      case OneOfSchema u -> oneOf(types, u, mode, expanding);
    };
  }

  /** The example of a referenced schema, or null when the reference is already being expanded. */
  private static String referenced(
      JavaTypeRenderer types, String name, Mode mode, Set<String> expanding) {
    if (!expanding.add(name)) {
      return "null";
    }
    try {
      return example(types, types.target(name), mode, expanding);
    } finally {
      expanding.remove(name);
    }
  }

  /**
   * The first option. When the union has a discriminator and that option is a record, the object
   * always carries the discriminator value that names the option.
   */
  private static String oneOf(
      JavaTypeRenderer types, OneOfSchema union, Mode mode, Set<String> expanding) {
    if (union.options().isEmpty()) {
      return "null";
    }
    Schema first = union.options().get(0);
    if (union.discriminator() == null
        || !(first instanceof RefSchema r)
        || !types.isRecord(types.target(r.name()))) {
      return example(types, first, mode, expanding);
    }
    String value = types.subtypeNames(union, r.name()).get(0);
    if (!expanding.add(r.name())) {
      return "null";
    }
    try {
      return object(types, types.target(r.name()), mode, expanding, union.discriminator(), value);
    } finally {
      expanding.remove(r.name());
    }
  }

  /**
   * An object of the required properties, in property order, with {@code key} set to {@code value}
   * when there is one. A property whose example is null is left out, as the SDK never sends a null
   * field.
   */
  private static String object(
      JavaTypeRenderer types,
      Schema schema,
      Mode mode,
      Set<String> expanding,
      @Nullable String key,
      @Nullable String value) {
    JavaTypeRenderer.Props props = types.propsOf(schema);
    Map<String, String> fields = new LinkedHashMap<>();
    for (Map.Entry<String, Schema> property : props.properties().entrySet()) {
      if (props.required().contains(property.getKey())) {
        String json = example(types, property.getValue(), mode, expanding);
        if (!json.equals("null")) {
          fields.put(property.getKey(), json);
        }
      }
    }
    if (key != null) {
      fields.put(key, jsonString(Objects.requireNonNull(value)));
    }
    return fields.entrySet().stream()
        .map(e -> jsonString(e.getKey()) + ":" + e.getValue())
        .collect(Collectors.joining(",", "{", "}"));
  }

  /**
   * The JSON of an enum's first value. A string enum is a string. A number enum is a string in an
   * argument, because Jackson reads a number enum only from a string, and a number on the wire.
   */
  private static String enumJson(EnumSchema e, Mode mode) {
    boolean quoted =
        e.type() == PrimitiveType.STRING
            || (e.type() == PrimitiveType.NUMBER && mode == Mode.ARGUMENT);
    return quoted ? jsonString(enumText(e)) : enumText(e);
  }

  /** The first value of an enum as the SDK writes it: a string raw, a number as Java prints it. */
  private static String enumText(EnumSchema e) {
    String raw = e.values().get(0);
    return switch (e.type()) {
      case STRING -> raw;
      case INTEGER -> String.valueOf(Integer.parseInt(raw));
      case NUMBER -> Double.toString(Double.parseDouble(raw));
      case BOOLEAN -> raw;
    };
  }

  /** The sample text of a primitive: a string's value, or a number or boolean as JSON writes it. */
  private static String sampleText(PrimitiveSchema p) {
    return switch (p.type()) {
      case STRING ->
          switch (Objects.toString(p.format(), "")) {
            case "date" -> "2024-01-01";
            case "date-time" -> "2024-01-01T00:00:00Z";
            case "uuid" -> "00000000-0000-0000-0000-000000000001";
            default -> "x";
          };
      case INTEGER -> "1";
      case NUMBER -> "1.5";
      case BOOLEAN -> "true";
    };
  }

  /** A JSON string literal for {@code value}. */
  private static String jsonString(String value) {
    StringBuilder out = new StringBuilder("\"");
    for (char c : value.toCharArray()) {
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        default -> {
          if (c < 0x20) {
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
   * Percent-encoding as the SDK's query string writes it: a space is a plus. The output matches
   * {@code java.net.URLEncoder} (UTF-8) without calling it, because generators may not use {@code
   * java.net}.
   */
  static String formEncode(String value) {
    return encode(value, true);
  }

  /**
   * Percent-encoding as the SDK writes a path segment or a cookie value: a space is %20. The output
   * matches {@code java.net.URLEncoder} (UTF-8) without calling it, because generators may not use
   * {@code java.net}.
   */
  static String segmentEncode(String value) {
    return encode(value, false);
  }

  private static String encode(String value, boolean spaceAsPlus) {
    StringBuilder out = new StringBuilder();
    for (byte b : value.getBytes(StandardCharsets.UTF_8)) {
      if ((b >= 'A' && b <= 'Z')
          || (b >= 'a' && b <= 'z')
          || (b >= '0' && b <= '9')
          || b == '.'
          || b == '-'
          || b == '*'
          || b == '_') {
        out.append((char) b);
      } else if (b == ' ' && spaceAsPlus) {
        out.append('+');
      } else {
        PathEncoding.appendPercentByte(out, b);
      }
    }
    return out.toString();
  }
}
