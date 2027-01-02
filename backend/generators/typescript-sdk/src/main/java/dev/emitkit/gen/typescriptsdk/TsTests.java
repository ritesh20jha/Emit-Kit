package dev.emitkit.gen.typescriptsdk;

import static java.util.stream.Collectors.joining;

import dev.emitkit.gen.core.FileKind;
import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.Templates;
import dev.emitkit.gen.core.TestExamples;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.Operation;
import dev.emitkit.spec.model.ParamLocation;
import dev.emitkit.spec.model.Parameter;
import dev.emitkit.spec.model.RequestBody;
import dev.emitkit.spec.model.Response;
import dev.emitkit.spec.model.Schema;
import dev.emitkit.spec.model.SecurityScheme;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The generated TypeScript tests: a recorded fake fetch, and one vitest file per resource. Each
 * operation is called through the client exactly as its resource method declares it, and the
 * recorded request is checked for method, path, query, headers, cookies, credentials and body. No
 * request leaves the machine. Example values come from {@link TestExamples}; the call plan comes
 * from {@link TsResources#calls}.
 */
public final class TsTests {

  /** The vitest version. GEN-29's toolchain image installs this same version. */
  public static final String VITEST_VERSION = "3.2.4";

  private static final Pattern PATH_TOKEN = Pattern.compile("\\{([^}]*)}");
  private static final String BASE_URL = "https://api.example.test";
  private static final String CHECK = " sends method, path, query, headers and body";

  private TsTests() {}

  /**
   * The test files under {@code root}: the fake transport, then one file per resource. A resource
   * with no operation gets no file, and with no resource file there are no tests at all, so nothing
   * is emitted: vitest fails when it finds no test file.
   */
  static List<GeneratedFile> files(
      ApiModel model, TsClientView view, String root, Templates templates) {
    List<GeneratedFile> resources = new ArrayList<>();
    for (TsResources.Group group : view.resources()) {
      List<TsResources.Call> calls = TsResources.calls(group);
      if (calls.isEmpty()) {
        continue;
      }
      String tests =
          calls.stream().map(call -> test(model, view, group, call)).collect(joining("\n\n"));
      resources.add(
          new GeneratedFile(
              root + "test/" + group.file() + ".test.ts",
              templates.render(
                  "test-resource.ts",
                  Map.of(
                      "className", view.className(),
                      "describeLiteral", TsClientView.quote(group.className()),
                      "tests", tests)),
              FileKind.GENERATED));
    }
    if (resources.isEmpty()) {
      return List.of();
    }
    List<GeneratedFile> files = new ArrayList<>();
    files.add(
        new GeneratedFile(
            root + "test/fake-transport.ts",
            templates.render("test-fake-transport.ts", Map.of()),
            FileKind.GENERATED));
    files.addAll(resources);
    return List.copyOf(files);
  }

  /** One {@code it} block: calls the method on a client with a fake fetch, then checks the call. */
  private static String test(
      ApiModel model, TsClientView view, TsResources.Group group, TsResources.Call call) {
    Operation op = call.op();
    Credential credential = credential(op, model);
    List<String> options = new ArrayList<>();
    options.add("baseUrl: " + TsClientView.quote(BASE_URL));
    options.add("fetch: recorded.fetch");
    if (credential != null) {
      options.add(credential.option());
    }
    List<String> lines = new ArrayList<>();
    lines.add("  it(" + TsClientView.quote(call.method() + CHECK) + ", async () => {");
    lines.add("    const recorded = fakeFetch(() => " + response(model, op) + ");");
    lines.add(
        "    const client = new " + view.className() + "({ " + String.join(", ", options) + " });");
    lines.add(
        "    await client."
            + group.member()
            + "."
            + call.method()
            + "("
            + arguments(call, model)
            + ");");
    lines.add("    expect(recorded.calls).toHaveLength(1);");
    lines.add("    const [request] = recorded.calls;");
    lines.add("    expect(request.method).toBe(" + TsClientView.quote(op.method()) + ");");
    lines.add(
        "    expect(request.url.pathname).toBe(new URL("
            + TsClientView.quote(BASE_URL)
            + " + "
            + pathExpression(op.path(), call.params(), model)
            + ").pathname);");
    for (TsResources.Input input : call.params()) {
      lines.addAll(parameterChecks(input, model));
    }
    if (credential == null) {
      lines.add("    expect(request.headers.has(\"authorization\")).toBe(false);");
    } else {
      lines.add(
          "    expect(request.headers.get("
              + TsClientView.quote(credential.header())
              + ")).toBe("
              + TsClientView.quote(credential.value())
              + ");");
    }
    lines.addAll(bodyChecks(op, model));
    lines.add("  });");
    return String.join("\n", lines);
  }

  /** The arguments of the call: the params object when there are params, then the body. */
  private static String arguments(TsResources.Call call, ApiModel model) {
    List<String> args = new ArrayList<>();
    if (!call.params().isEmpty()) {
      args.add(
          call.params().stream()
              .map(input ->
                  TsTypeRenderer.propertyKey(input.key())
                      + ": "
                      + TestExamples.json(TestExamples.example(input.param().schema(), model)))
              .collect(joining(", ", "{ ", " }")));
    }
    RequestBody body = call.op().requestBody();
    if (body != null) {
      args.add(TestExamples.json(TestExamples.example(body.schema(), model)));
    }
    return String.join(", ", args);
  }

  /**
   * The fake response: the first 2xx response, with the example body as JSON. No body when there is
   * no schema or the status is 204.
   */
  private static String response(ApiModel model, Operation op) {
    Response success = TsResources.success(op);
    if (success == null) {
      return "new Response(null, { status: 200 })";
    }
    int status = TestExamples.statusOf(success.status());
    Schema schema = success.schema();
    if (schema == null || status == 204) {
      return "new Response(null, { status: " + status + " })";
    }
    String body = TestExamples.json(TestExamples.example(schema, model));
    return "new Response(JSON.stringify("
        + body
        + "), { status: "
        + status
        + ", headers: { \"content-type\": \"application/json\" } })";
  }

  /** The checks on the request's body and content type. */
  private static List<String> bodyChecks(Operation op, ApiModel model) {
    RequestBody body = op.requestBody();
    if (body == null) {
      return List.of("    expect(request.body).toBeNull();");
    }
    String example = TestExamples.json(TestExamples.example(body.schema(), model));
    return List.of(
        "    expect(request.headers.get(\"content-type\")).toBe(\"application/json\");",
        "    expect(JSON.parse(request.body ?? \"null\")).toEqual(" + example + ");");
  }

  /** The checks on one parameter as the client sends it. Path parameters are in the pathname. */
  private static List<String> parameterChecks(TsResources.Input input, ApiModel model) {
    Parameter param = input.param();
    Object example = TestExamples.example(param.schema(), model);
    return switch (param.in()) {
      case PATH -> List.of();
      case QUERY ->
          List.of(
              expectValue(
                  "request.url.searchParams.get(" + TsClientView.quote(param.name()) + ")",
                  example));
      case HEADER ->
          List.of(
              expectValue(
                  "request.headers.get("
                      + TsClientView.quote(param.name().toLowerCase(Locale.ROOT))
                      + ")",
                  example));
      case COOKIE -> List.of(cookieCheck(param.name(), example));
    };
  }

  /**
   * {@code expect(accessor)} equal to the wire form of {@code example}, or null when there is none.
   */
  private static String expectValue(String accessor, @Nullable Object example) {
    String wire = wire(example);
    return wire == null
        ? "    expect(" + accessor + ").toBeNull();"
        : "    expect(" + accessor + ").toBe(" + TsClientView.quote(wire) + ");";
  }

  /** The cookie entry {@code name=encoded value} among the Cookie header's entries. */
  private static String cookieCheck(String name, @Nullable Object example) {
    String wire = wire(example);
    if (wire == null) {
      return "    expect(request.headers.get(\"cookie\") ?? \"\").not.toContain("
          + TsClientView.quote(name + "=")
          + ");";
    }
    return "    expect(request.headers.get(\"cookie\")?.split(\"; \")).toContain("
        + TsClientView.quote(name + "=")
        + " + encodeURIComponent("
        + TsClientView.quote(wire)
        + "));";
  }

  /**
   * The expected path as a TypeScript expression: literal text, with each path parameter's example
   * URL-encoded. A {@code {token}} with no matching parameter stays literal, as in the client. The
   * test parses it with {@code new URL}, as the client does, so characters the URL parser encodes
   * (braces, spaces, non-ASCII) compare equal. Mirrors {@code TsResources.path}; keep the token
   * matching in step.
   */
  private static String pathExpression(
      String template, List<TsResources.Input> params, ApiModel model) {
    List<String> parts = new ArrayList<>();
    Matcher m = PATH_TOKEN.matcher(template);
    int last = 0;
    while (m.find()) {
      String name = m.group(1);
      TsResources.Input input =
          params.stream()
              .filter(i -> i.param().in() == ParamLocation.PATH && i.param().name().equals(name))
              .findFirst()
              .orElse(null);
      if (input == null) {
        continue;
      }
      if (m.start() > last) {
        parts.add(TsClientView.quote(template.substring(last, m.start())));
      }
      Object example = TestExamples.example(input.param().schema(), model);
      parts.add("encodeURIComponent(" + TsClientView.quote(string(example)) + ")");
      last = m.end();
    }
    if (last < template.length() || parts.isEmpty()) {
      parts.add(TsClientView.quote(template.substring(last)));
    }
    return String.join(" + ", parts);
  }

  /**
   * The credential a test passes to the client and the header that must then carry it, or null when
   * the operation is called without one. The scheme is chosen by {@link
   * TestExamples#credentialScheme}.
   */
  private static @Nullable Credential credential(Operation op, ApiModel model) {
    SecurityScheme scheme = TestExamples.credentialScheme(op, model);
    if (scheme == null) {
      return null;
    }
    TestExamples.CredentialHeader expected = TestExamples.credentialHeader(scheme);
    return new Credential(option(scheme), expected.name(), expected.value());
  }

  /** The client option that passes the credential of {@code scheme}, in TypeScript. */
  private static String option(SecurityScheme scheme) {
    if (scheme.kind() == SecurityScheme.Kind.HTTP && "bearer".equalsIgnoreCase(scheme.scheme())) {
      return "bearerToken: " + TsClientView.quote(TestExamples.TEST_TOKEN);
    }
    if (scheme.kind() == SecurityScheme.Kind.HTTP) {
      return "basic: { username: "
          + TsClientView.quote(TestExamples.TEST_USERNAME)
          + ", password: "
          + TsClientView.quote(TestExamples.TEST_PASSWORD)
          + " }";
    }
    return "apiKey: " + TsClientView.quote(TestExamples.TEST_API_KEY);
  }

  /**
   * A credential: the client option that passes it, and the header and value the request must
   * carry.
   */
  private record Credential(String option, String header, String value) {}

  /**
   * The string the client's {@code String(value)} gives: arrays are joined with commas, objects are
   * {@code [object Object]}, and whole doubles drop their fraction.
   */
  private static String string(@Nullable Object value) {
    return switch (value) {
      case null -> "null";
      case Map<?, ?> map -> "[object Object]";
      case List<?> list ->
          list.stream().map(item -> item == null ? "" : string(item)).collect(joining(","));
      case Double d when d == Math.rint(d) && Math.abs(d) < 1e15 -> String.valueOf(d.longValue());
      default -> String.valueOf(value);
    };
  }

  /**
   * The value the client sends for a query, header or cookie parameter: objects as JSON, other
   * values as {@link #string}. Null when the client sends nothing.
   */
  private static @Nullable String wire(@Nullable Object value) {
    if (value == null) {
      return null;
    }
    return value instanceof Map<?, ?> ? TestExamples.json(value) : string(value);
  }
}
