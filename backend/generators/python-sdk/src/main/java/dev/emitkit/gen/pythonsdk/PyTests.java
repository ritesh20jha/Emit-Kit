package dev.emitkit.gen.pythonsdk;

import static java.util.stream.Collectors.joining;

import dev.emitkit.gen.core.FileKind;
import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.Templates;
import dev.emitkit.gen.core.TestExamples;
import dev.emitkit.gen.pythonsdk.PyResources.Arg;
import dev.emitkit.gen.pythonsdk.PyResources.Call;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.Operation;
import dev.emitkit.spec.model.ParamLocation;
import dev.emitkit.spec.model.Parameter;
import dev.emitkit.spec.model.RequestBody;
import dev.emitkit.spec.model.Response;
import dev.emitkit.spec.model.Schema;
import dev.emitkit.spec.model.SecurityScheme;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * The generated Python tests: a pytest fixture that gives a fake httpx transport, and one test
 * module per resource module. Each operation is called through the sync client exactly as its
 * resource method declares it, and the recorded request is checked for method, path, query,
 * headers, cookies, credentials and body. No request leaves the machine.
 *
 * <p>Example values come from {@link TestExamples}; the call plan from {@link PyResources#calls}.
 * The expected wire form is the one the Python client sends: path values are {@code str(value)},
 * booleans in query, header and cookie values are {@code true} and {@code false}, and lists are
 * comma-joined in headers and repeated in the query.
 */
public final class PyTests {

  /** The pytest version. GEN-29's toolchain image installs this same version. */
  public static final String PYTEST_VERSION = "8.4.1";

  private static final String BASE_URL = "https://api.example.test";
  private static final String CHECK = "_sends_method_path_query_headers_body";
  private static final Pattern PATH_TOKEN = Pattern.compile("\\{([^{}]*)}");
  private static final Pattern STRING_LITERAL = Pattern.compile("\"(?:[^\"\\\\]|\\\\.)*\"");
  private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
  private static final List<String> TYPING =
      List.of("Annotated", "Any", "Literal", "Optional", "Union");
  private static final List<String> PYDANTIC = List.of("Field", "TypeAdapter");

  /** The header and value the request must carry, and the client option that sends them. */
  private record Credential(String option, String header, String value) {}

  private PyTests() {}

  /**
   * The test files under {@code root}: the fixture, then one module per resource module. A module
   * with no call gets no file, and with no module file there are no tests at all, so nothing is
   * emitted: pytest exits 5 when it collects no test.
   */
  static List<GeneratedFile> files(
      ApiModel model, PyTypeRenderer types, PyClientView view, String root, Templates templates) {
    List<GeneratedFile> modules = new ArrayList<>();
    Map<String, String> attributes = new HashMap<>();
    for (PyClientView.Resource resource : view.resources()) {
      attributes.put(resource.module(), resource.attribute());
    }
    for (var entry : PyResources.modules(model).entrySet()) {
      String module = entry.getKey();
      String attribute = attributes.get(module);
      if (attribute == null) {
        throw new IllegalStateException("no resource attribute for module " + module);
      }
      List<Call> calls = PyResources.calls(entry.getValue(), types);
      if (calls.isEmpty()) {
        continue;
      }
      Set<String> models = new TreeSet<>();
      calls.forEach(call -> models.addAll(call.models()));
      // A model that shares the client's name would shadow it, so the client is imported under an
      // alias in that module, as resource.py aliases it.
      String client = models.contains(view.className()) ? "_" + view.className() : view.className();
      List<String> tests = new ArrayList<>();
      for (Call call : calls) {
        tests.add(test(model, client, attribute, call));
      }
      String body = String.join("\n\n\n", tests);
      Set<String> used = identifiers(body);
      models.retainAll(used);
      modules.add(
          new GeneratedFile(
              root + "tests/test_" + module + ".py",
              templates.render(
                  "test_resource.py",
                  Map.of("imports", imports(used, models, view, client), "tests", body)),
              FileKind.GENERATED));
    }
    if (modules.isEmpty()) {
      return List.of();
    }
    List<GeneratedFile> files = new ArrayList<>();
    files.add(
        new GeneratedFile(
            root + "tests/conftest.py",
            templates.render("conftest.py", Map.of()),
            FileKind.GENERATED));
    files.addAll(modules);
    return List.copyOf(files);
  }

  /**
   * One test function: calls the method on a client with a fake transport, then checks the call.
   */
  private static String test(ApiModel model, String client, String attribute, Call call) {
    Operation op = call.op();
    SecurityScheme scheme = TestExamples.credentialScheme(op, model);
    Credential credential = scheme == null ? null : credential(scheme);
    List<String> options = new ArrayList<>();
    options.add("base_url=" + PyClientView.quote(BASE_URL));
    options.add("http_client=httpx.Client(transport=transport)");
    if (credential != null) {
      options.add(credential.option());
    }
    List<String> lines = new ArrayList<>();
    lines.add("def test_" + call.method() + CHECK + "(fake_transport) -> None:");
    lines.add("    transport, calls = fake_transport(lambda _: " + response(op, model) + ")");
    lines.add("    client = " + client + "(" + String.join(", ", options) + ")");
    lines.add(
        "    client." + attribute + "." + call.method() + "(" + arguments(op, call, model) + ")");
    lines.add("    assert len(calls) == 1");
    lines.add("    call = calls[0]");
    lines.add(
        "    assert call.method == " + PyClientView.quote(op.method().toUpperCase(Locale.ROOT)));
    lines.add("    assert httpx.URL(call.url).path == " + pathExpression(op, call, model));
    for (Arg arg : call.args()) {
      Parameter param = arg.param();
      if (param != null) {
        lines.addAll(parameterChecks(param, arg, model));
      }
    }
    if (credential == null) {
      lines.add("    assert \"authorization\" not in call.headers");
    } else {
      lines.add(
          "    assert call.headers["
              + PyClientView.quote(credential.header())
              + "] == "
              + PyClientView.quote(credential.value()));
    }
    lines.addAll(bodyChecks(op, model));
    return String.join("\n", lines);
  }

  /** The client option that passes {@code scheme}'s credential, and the header that carries it. */
  private static Credential credential(SecurityScheme scheme) {
    TestExamples.CredentialHeader expected = TestExamples.credentialHeader(scheme);
    String option;
    if (scheme.kind() == SecurityScheme.Kind.HTTP && "bearer".equalsIgnoreCase(scheme.scheme())) {
      option = "bearer_token=" + PyClientView.quote(TestExamples.TEST_TOKEN);
    } else if (scheme.kind() == SecurityScheme.Kind.HTTP) {
      option =
          "basic=("
              + PyClientView.quote(TestExamples.TEST_USERNAME)
              + ", "
              + PyClientView.quote(TestExamples.TEST_PASSWORD)
              + ")";
    } else {
      option = "api_key=" + PyClientView.quote(TestExamples.TEST_API_KEY);
    }
    return new Credential(option, expected.name(), expected.value());
  }

  /**
   * The fake response: the first 2xx response that has a schema, which is the one the method
   * parses, with its example body as JSON. Without one, the first 2xx response with no body. A 204
   * has no body.
   */
  private static String response(Operation op, ApiModel model) {
    Response withSchema = null;
    Response first = null;
    for (Response response : op.responses().values()) {
      if (response.status().startsWith("2")) {
        if (first == null) {
          first = response;
        }
        if (withSchema == null && response.schema() != null) {
          withSchema = response;
        }
      }
    }
    Response chosen = withSchema != null ? withSchema : first;
    int status = chosen == null ? 200 : TestExamples.statusOf(chosen.status());
    Schema schema = withSchema == null ? null : withSchema.schema();
    if (schema == null || status == 204) {
      return "httpx.Response(" + status + ")";
    }
    String text = TestExamples.json(TestExamples.example(schema, model));
    return "httpx.Response("
        + status
        + ", headers={\"content-type\": \"application/json\"}, text="
        + PyClientView.quote(text)
        + ")";
  }

  /** The keyword arguments of the call, in signature order. */
  private static String arguments(Operation op, Call call, ApiModel model) {
    return call.args().stream()
        .map(arg -> arg.pyName() + "=" + argValue(arg, schemaOf(op, arg), model))
        .collect(joining(", "));
  }

  /**
   * The Python value a test passes for an argument: a primitive as its literal, and anything else
   * validated from its literal by the annotation the signature uses. The client dumps that value
   * again, so the sent form is the example.
   */
  private static String argValue(Arg arg, Schema schema, ApiModel model) {
    String literal = pyLiteral(TestExamples.example(schema, model));
    return PyResources.isPrimitive(schema)
        ? literal
        : "TypeAdapter(" + arg.type() + ").validate_python(" + literal + ")";
  }

  private static Schema schemaOf(Operation op, Arg arg) {
    Parameter param = arg.param();
    if (param != null) {
      return param.schema();
    }
    RequestBody body = op.requestBody();
    if (body == null) {
      throw new IllegalStateException("argument " + arg.pyName() + " has no schema");
    }
    return body.schema();
  }

  /**
   * The checks on one parameter as the client sends it. A scalar, or a list of scalars, is checked
   * exactly. An object is checked against its dumped form, which is what the client sends. A list
   * that holds objects or lists is checked for presence only. Path parameters are checked in the
   * path.
   */
  private static List<String> parameterChecks(Parameter param, Arg arg, ApiModel model) {
    Object example = TestExamples.example(param.schema(), model);
    String name = param.name();
    return switch (param.in()) {
      case PATH -> List.of();
      case QUERY -> queryCheck(name, example, dumpOf(arg, param.schema(), model));
      case HEADER ->
          headerCheck(name.toLowerCase(Locale.ROOT), example, dumpOf(arg, param.schema(), model));
      case COOKIE -> cookieCheck(name, example);
    };
  }

  private static List<String> queryCheck(String name, @Nullable Object example, String dump) {
    String params = "httpx.URL(call.url).params";
    if (example == null) {
      return List.of("    assert " + PyClientView.quote(name) + " not in " + params);
    }
    if (example instanceof Map<?, ?>) {
      return List.of("    assert " + params + ".get(" + PyClientView.quote(name) + ") == " + dump);
    }
    if (!flat(example)) {
      return List.of("    assert " + PyClientView.quote(name) + " in " + params);
    }
    if (example instanceof List<?> items) {
      String values =
          items.stream()
              .map(item -> PyClientView.quote(headerText(item)))
              .collect(joining(", ", "[", "]"));
      return List.of(
          "    assert " + params + ".get_list(" + PyClientView.quote(name) + ") == " + values);
    }
    return List.of(
        "    assert "
            + params
            + ".get("
            + PyClientView.quote(name)
            + ") == "
            + PyClientView.quote(headerText(example)));
  }

  private static List<String> headerCheck(String name, @Nullable Object example, String dump) {
    String header = "call.headers[" + PyClientView.quote(name) + "]";
    if (example == null) {
      return List.of("    assert " + PyClientView.quote(name) + " not in call.headers");
    }
    if (example instanceof Map<?, ?>) {
      return List.of("    assert " + header + " == " + dump);
    }
    if (!flat(example)) {
      return List.of("    assert " + PyClientView.quote(name) + " in call.headers");
    }
    return List.of("    assert " + header + " == " + PyClientView.quote(headerText(example)));
  }

  private static List<String> cookieCheck(String name, @Nullable Object example) {
    String prefix = name + "=";
    String jar = "call.headers.get(\"cookie\", \"\").split(\"; \")";
    if (example == null) {
      return List.of(
          "    assert not any(part.startswith("
              + PyClientView.quote(prefix)
              + ") for part in "
              + jar
              + ")");
    }
    if (!flat(example)) {
      return List.of(
          "    assert any(part.startswith("
              + PyClientView.quote(prefix)
              + ") for part in "
              + jar
              + ")");
    }
    return List.of("    assert " + PyClientView.quote(prefix + cookieText(example)) + " in " + jar);
  }

  /**
   * The expected pathname as a Python expression: literal text, with each path parameter's value in
   * the form the client writes into it. The pathname is decoded by httpx, so the value is compared
   * unencoded. A {@code {token}} with no matching parameter stays literal, as in the client.
   * Mirrors {@code PyResources.pathExpr}; keep the token matching in step.
   */
  private static String pathExpression(Operation op, Call call, ApiModel model) {
    String template = op.path();
    List<String> parts = new ArrayList<>();
    StringBuilder text = new StringBuilder();
    Matcher m = PATH_TOKEN.matcher(template);
    int last = 0;
    while (m.find()) {
      Arg arg = pathArg(call, m.group(1));
      if (arg == null) {
        continue;
      }
      text.append(template, last, m.start());
      last = m.end();
      Schema schema = schemaOf(op, arg);
      Object example = TestExamples.example(schema, model);
      if (example instanceof Map<?, ?> || (example instanceof List<?> && !flat(example))) {
        if (text.length() > 0) {
          parts.add(literal(text));
        }
        parts.add(dumpOf(arg, schema, model));
      } else {
        text.append(pyStr(example));
      }
    }
    text.append(template, last, template.length());
    if (text.length() > 0 || parts.isEmpty()) {
      parts.add(literal(text));
    }
    return String.join(" + ", parts);
  }

  /** The text so far as a string literal, which empties the text. */
  private static String literal(StringBuilder text) {
    String out = PyClientView.quote(text.toString());
    text.setLength(0);
    return out;
  }

  private static @Nullable Arg pathArg(Call call, String name) {
    for (Arg arg : call.args()) {
      Parameter param = arg.param();
      if (param != null && param.in() == ParamLocation.PATH && param.name().equals(name)) {
        return arg;
      }
    }
    return null;
  }

  /**
   * {@code str()} of the value as the client dumps it: the form a Python object takes on the wire.
   */
  private static String dumpOf(Arg arg, Schema schema, ApiModel model) {
    return "str(TypeAdapter("
        + arg.type()
        + ").dump_python("
        + argValue(arg, schema, model)
        + ", mode=\"json\"))";
  }

  /** The checks on the request's body and content type. */
  private static List<String> bodyChecks(Operation op, ApiModel model) {
    RequestBody body = op.requestBody();
    if (body == null) {
      return List.of("    assert call.body is None");
    }
    return List.of(
        "    assert call.headers[\"content-type\"] == \"application/json\"",
        "    assert json.loads(call.body) == "
            + pyLiteral(TestExamples.example(body.schema(), model)));
  }

  /** The module's import block: only the names its tests use. */
  private static String imports(
      Set<String> used, Set<String> models, PyClientView view, String client) {
    List<String> stdlib = new ArrayList<>();
    if (used.contains("json")) {
      stdlib.add("import json");
    }
    List<String> typing = TYPING.stream().filter(used::contains).toList();
    if (!typing.isEmpty()) {
      stdlib.add("from typing import " + String.join(", ", typing));
    }
    List<String> thirdParty = new ArrayList<>(List.of("import httpx"));
    List<String> pydantic = PYDANTIC.stream().filter(used::contains).toList();
    if (!pydantic.isEmpty()) {
      thirdParty.add("from pydantic import " + String.join(", ", pydantic));
    }
    List<String> local = new ArrayList<>();
    String alias = client.equals(view.className()) ? "" : " as " + client;
    local.add("from " + view.packageDir() + ".client import " + view.className() + alias);
    if (!models.isEmpty()) {
      local.add("from " + view.packageDir() + ".models import " + String.join(", ", models));
    }
    return Stream.of(stdlib, thirdParty, local)
        .filter(group -> !group.isEmpty())
        .map(group -> String.join("\n", group))
        .collect(joining("\n\n"));
  }

  /** The identifiers in code, with the contents of its string literals left out. */
  private static Set<String> identifiers(String code) {
    Set<String> out = new TreeSet<>();
    Matcher m = IDENTIFIER.matcher(STRING_LITERAL.matcher(code).replaceAll("\"\""));
    while (m.find()) {
      out.add(m.group());
    }
    return out;
  }

  /** Whether a value is a scalar, or a list of scalars: the values sent the same way everywhere. */
  private static boolean flat(@Nullable Object value) {
    return scalar(value)
        || (value instanceof List<?> items && items.stream().allMatch(PyTests::scalar));
  }

  private static boolean scalar(@Nullable Object value) {
    return value instanceof String
        || value instanceof Long
        || value instanceof Double
        || value instanceof Boolean;
  }

  /** The text a query, header or cookie value takes in the client: _header_text. */
  private static String headerText(@Nullable Object value) {
    return switch (value) {
      case Boolean b -> b ? "true" : "false";
      case List<?> items -> items.stream().map(PyTests::headerText).collect(joining(","));
      default -> pyStr(value);
    };
  }

  /** The text a cookie value takes in the client: _cookie_text, each item URL-encoded. */
  static String cookieText(Object value) {
    if (value instanceof List<?> items) {
      return items.stream().map(item -> pyQuote(headerText(item))).collect(joining(","));
    }
    return pyQuote(headerText(value));
  }

  /** Python's {@code urllib.parse.quote(text, safe="")}. */
  static String pyQuote(String text) {
    StringBuilder out = new StringBuilder();
    for (byte b : text.getBytes(StandardCharsets.UTF_8)) {
      int c = b & 0xFF;
      boolean unreserved =
          (c >= 'A' && c <= 'Z')
              || (c >= 'a' && c <= 'z')
              || (c >= '0' && c <= '9')
              || c == '_'
              || c == '.'
              || c == '-'
              || c == '~';
      if (unreserved) {
        out.append((char) c);
      } else {
        out.append(String.format(Locale.ROOT, "%%%02X", c));
      }
    }
    return out.toString();
  }

  /** Python's {@code str()} of an example value. */
  private static String pyStr(@Nullable Object value) {
    return switch (value) {
      case null -> "None";
      case Boolean b -> b ? "True" : "False";
      case String s -> s;
      case List<?> items -> items.stream().map(PyTests::pyRepr).collect(joining(", ", "[", "]"));
      case Map<?, ?> map ->
          map.entrySet().stream()
              .map(e -> pyRepr(e.getKey()) + ": " + pyRepr(e.getValue()))
              .collect(joining(", ", "{", "}"));
      default -> String.valueOf(value);
    };
  }

  /** Python's {@code repr()} of an example value, as it appears inside {@code str()} of a list. */
  private static String pyRepr(@Nullable Object value) {
    if (value instanceof String s) {
      return "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'";
    }
    return pyStr(value);
  }

  /** The Python literal of an example value, as it is written in a test. */
  static String pyLiteral(@Nullable Object value) {
    return switch (value) {
      case null -> "None";
      case Boolean b -> b ? "True" : "False";
      case String s -> PyClientView.quote(s);
      case Long n -> n.toString();
      case Double d -> d.toString();
      case List<?> items -> items.stream().map(PyTests::pyLiteral).collect(joining(", ", "[", "]"));
      case Map<?, ?> map ->
          map.entrySet().stream()
              .map(e -> pyLiteral(e.getKey()) + ": " + pyLiteral(e.getValue()))
              .collect(joining(", ", "{", "}"));
      default -> throw new IllegalArgumentException("not an example value: " + value);
    };
  }
}
