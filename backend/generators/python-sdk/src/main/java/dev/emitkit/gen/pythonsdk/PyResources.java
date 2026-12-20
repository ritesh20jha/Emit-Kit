package dev.emitkit.gen.pythonsdk;

import dev.emitkit.gen.core.FileKind;
import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.Templates;
import dev.emitkit.gen.pythonsdk.PyClientView.Literal;
import dev.emitkit.gen.pythonsdk.PyTypeRenderer.Scope;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.ArraySchema;
import dev.emitkit.spec.model.Operation;
import dev.emitkit.spec.model.ParamLocation;
import dev.emitkit.spec.model.Parameter;
import dev.emitkit.spec.model.PrimitiveSchema;
import dev.emitkit.spec.model.Schema;
import dev.emitkit.spec.naming.Language;
import dev.emitkit.spec.naming.NameStrategy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * The resource modules, {@code {pkg}/resources/{tag}.py}: one module per tag, each with a sync
 * {@code {Tag}Resource} and an {@code Async{Tag}Resource} holding one method per operation. Path
 * path, query, header and cookie parameters and the request body are keyword-only arguments.
 */
final class PyResources {

  /** Argument names the method body needs: a parameter of one of these would shadow them. */
  private static final Set<String> ARG_SHADOWS = Set.of("list", "response", "self", "str");

  /**
   * Lower-case header names the SDK sets itself: the credentials and the request's media types. An
   * operation's parameter of one of these names is not an argument.
   */
  private static final Set<String> RESERVED_HEADERS =
      Set.of("accept", "authorization", "content-type");

  private static final Pattern PLACEHOLDER = Pattern.compile("\\{([^{}]*)}");
  private static final Set<String> TYPING =
      Set.of("Annotated", "Any", "Literal", "Optional", "Union");
  private static final Set<String> PYDANTIC = Set.of("Field", "TypeAdapter");

  private PyResources() {}

  /** One method, sync or async. {@code def} is {@code "def "} or {@code "async def "}. */
  record Method(
      String def,
      String name,
      String signature,
      String returnType,
      boolean hasDoc,
      String doc,
      List<Literal> lines) {}

  /** A resource module as the template reads it. */
  record ResourceModule(
      String classDoc,
      String className,
      String asyncClassName,
      String clientClass,
      String asyncClientClass,
      String imports,
      boolean hasDropNone,
      List<Method> syncMethods,
      List<Method> asyncMethods) {}

  /**
   * One argument of a resource method: the keyword name, the parameter it carries (null for the
   * body), whether it is the body, and the bare annotation the signature gives it.
   */
  record Arg(String pyName, @Nullable Parameter param, boolean isBody, String type) {}

  /**
   * One operation as its resource method is called: the method name, its arguments in signature
   * order, and the names the argument annotations use (imports, and models of the models module).
   */
  record Call(
      Operation op, String method, List<Arg> args, Set<String> imports, Set<String> models) {}

  /** A method before its sync or async form is chosen. */
  private record Plan(
      Operation op,
      String name,
      List<String> args,
      List<Arg> kwargs,
      String returnType,
      String adapter,
      String doc,
      List<String> request,
      Set<String> imports,
      Set<String> models) {}

  /** The operations of each resource module, keyed by module file stem, in model order. */
  static Map<String, List<Operation>> modules(ApiModel model) {
    NameStrategy names = NameStrategy.forLanguage(Language.PYTHON);
    Map<String, List<Operation>> byModule = new LinkedHashMap<>();
    for (Operation op : model.operations()) {
      byModule.computeIfAbsent(names.file(op.tag()), k -> new ArrayList<>()).add(op);
    }
    return byModule;
  }

  /**
   * The call plan of one module's operations, in method order: how each resource method is called.
   * It is built by the same code as the methods, so the names cannot drift.
   */
  static List<Call> calls(List<Operation> ops, PyTypeRenderer types) {
    NameStrategy names = NameStrategy.forLanguage(Language.PYTHON);
    return plans(ops, types, names).stream()
        .map(p -> new Call(p.op(), p.name(), p.kwargs(), p.imports(), p.models()))
        .toList();
  }

  static List<GeneratedFile> files(
      ApiModel model, PyTypeRenderer types, PyClientView view, String pkg, Templates templates) {
    NameStrategy names = NameStrategy.forLanguage(Language.PYTHON);
    List<GeneratedFile> files = new ArrayList<>();
    for (var entry : modules(model).entrySet()) {
      ResourceModule module = module(entry.getValue(), types, view, names);
      files.add(
          new GeneratedFile(
              pkg + "resources/" + entry.getKey() + ".py",
              templates.render("resource.py", module),
              FileKind.GENERATED));
    }
    return files;
  }

  /** Operations are grouped by module name, so tags such as "user" and "User" share one module. */
  private static ResourceModule module(
      List<Operation> ops, PyTypeRenderer types, PyClientView view, NameStrategy names) {
    String tag = ops.get(0).tag();
    String className = names.type(tag) + "Resource";
    List<Plan> plans = plans(ops, types, names);
    Set<String> imports = new TreeSet<>();
    Scope scope = Scope.complete(imports);
    for (Plan plan : plans) {
      imports.addAll(plan.imports());
      scope.names.addAll(plan.models());
    }
    return new ResourceModule(
        PyClientView.docText(tag),
        className,
        "Async" + className,
        "_" + view.className(),
        "_" + view.asyncClassName(),
        imports(scope, view),
        imports.contains("_drop_none"),
        plans.stream().map(p -> method(p, false)).toList(),
        plans.stream().map(p -> method(p, true)).toList());
  }

  /** The plans of one module's operations, in order, sharing one space of method names. */
  private static List<Plan> plans(List<Operation> ops, PyTypeRenderer types, NameStrategy names) {
    Set<String> methodNames = new HashSet<>();
    List<Plan> plans = new ArrayList<>();
    for (Operation op : ops) {
      plans.add(plan(op, types, names, Scope.complete(new TreeSet<>()), methodNames));
    }
    return plans;
  }

  private static Plan plan(
      Operation op,
      PyTypeRenderer types,
      NameStrategy names,
      Scope scope,
      Set<String> methodNames) {
    Set<String> argNames = new HashSet<>(ARG_SHADOWS);
    List<String> args = new ArrayList<>();
    List<Arg> kwargs = new ArrayList<>();
    Map<String, String> pathNames = new HashMap<>();
    List<String> query = new ArrayList<>();
    List<String> headers = new ArrayList<>();
    List<String> cookies = new ArrayList<>();
    // The location of the first parameter that took each argument name, so that a later parameter
    // from another location with the same name can take a location-prefixed one.
    Map<String, ParamLocation> firstLocation = new HashMap<>();
    for (Parameter p : op.parameters()) {
      if (p.in() == ParamLocation.HEADER && RESERVED_HEADERS.contains(lower(p.name()))) {
        continue;
      }
      String base = names.member(p.name());
      ParamLocation first = firstLocation.putIfAbsent(base, p.in());
      String py =
          first != null && first != p.in()
              ? PyTypeRenderer.unique(lower(p.in().name()) + "_" + base, argNames)
              : PyTypeRenderer.unique(base, argNames);
      String type = types.typeOf(p.schema(), PyTypeRenderer.hint(op, p.name()), scope);
      boolean path = p.in() == ParamLocation.PATH;
      boolean required = path || p.required();
      String annotated = annotated(type, required, p.schema(), scope);
      boolean optional = !path && (!p.required() || p.schema().nullable());
      String value = sentValue(p.schema(), type, optional, py, scope);
      String entry = PyClientView.quote(p.name()) + ": " + value;
      switch (p.in()) {
        case PATH -> {
          pathNames.put(p.name(), value);
          args.add(py + ": " + annotated);
        }
        case QUERY -> {
          query.add(entry);
          args.add(keywordArg(py, type, p.required(), p.schema(), scope));
        }
        case HEADER -> {
          headers.add(entry);
          args.add(keywordArg(py, type, p.required(), p.schema(), scope));
        }
        case COOKIE -> {
          cookies.add(entry);
          args.add(keywordArg(py, type, p.required(), p.schema(), scope));
        }
      }
      kwargs.add(new Arg(py, p, false, type));
    }
    List<String> request = new ArrayList<>();
    request.add(PyClientView.quote(op.method().toUpperCase(Locale.ROOT)));
    request.add(pathExpr(op.path(), pathNames, scope));
    if (!query.isEmpty()) {
      scope.use("Any");
      request.add("query=" + scope.use("_drop_none") + "({" + String.join(", ", query) + "})");
    }
    if (!headers.isEmpty()) {
      request.add("headers={" + String.join(", ", headers) + "}");
    }
    if (!cookies.isEmpty()) {
      request.add("cookies={" + String.join(", ", cookies) + "}");
    }
    if (op.requestBody() != null) {
      String py = PyTypeRenderer.unique("body", argNames);
      Schema schema = op.requestBody().schema();
      String type = types.typeOf(schema, PyTypeRenderer.hint(op, "request"), scope);
      boolean required = op.requestBody().required();
      args.add(keywordArg(py, type, required, schema, scope));
      kwargs.add(new Arg(py, null, true, type));
      // Typed as Any: the body is only serialised, and pydantic 2.8's stubs type a union's adapter
      // as Never, which mypy --strict would reject.
      String dump =
          scope.use("TypeAdapter")
              + "["
              + scope.use("Any")
              + "]("
              + type
              + ").dump_python("
              + py
              + ", mode=\"json\", by_alias=True, exclude_unset=True)";
      request.add("json_body=" + (required ? dump : "None if " + py + " is None else " + dump));
    }
    // The effective requirement: the operation's own, or the document's when it has none.
    // One list per alternative; the client sends the first whose credentials it holds.
    String security =
        op.securityRequirements().stream()
            .map(alternative ->
                "["
                    + String.join(", ", alternative.stream().map(PyClientView::quote).toList())
                    + "]")
            .collect(Collectors.joining(", ", "[", "]"));
    request.add("security=" + security);
    Schema response = PyTypeRenderer.successSchema(op);
    String returnType =
        response == null
            ? "None"
            : types.typeOf(response, PyTypeRenderer.hint(op, "response"), scope);
    String adapter = response == null ? null : scope.use("TypeAdapter") + "(" + returnType + ")";
    String doc = doc(op.summary(), op.description());
    String name = PyTypeRenderer.unique(names.member(op.operationId()), methodNames);
    return new Plan(
        op,
        name,
        args,
        kwargs,
        returnType,
        adapter,
        doc,
        request,
        Set.copyOf(scope.imports),
        Set.copyOf(scope.names));
  }

  /**
   * The docstring text of an operation: its summary, then its description after a blank line when
   * both exist and differ. A description that repeats the summary adds nothing. The text is not
   * wrapped in quotes; lines after the first are indented to the method body.
   */
  static String doc(String summary, String description) {
    String title = summary == null ? "" : PyClientView.plainText(summary);
    String body = description == null ? "" : PyClientView.plainText(description);
    if (body.isEmpty() || body.equals(title)) {
      return PyClientView.docText(title);
    }
    String text = docLines(description);
    return title.isEmpty() ? text : PyClientView.docText(title) + "\n\n        " + text;
  }

  /** The lines of a description, escaped and indented to the method body, without blank edges. */
  private static String docLines(String description) {
    StringBuilder out = new StringBuilder();
    for (String line : description.strip().split("\\R", -1)) {
      String text = PyClientView.docText(line);
      if (out.length() > 0) {
        out.append(text.isEmpty() ? "\n" : "\n        ");
      }
      out.append(text);
    }
    return out.toString();
  }

  private static String lower(String text) {
    return text.toLowerCase(Locale.ROOT);
  }

  /** A keyword-only argument: required, or defaulting to None with an Optional type. */
  private static String keywordArg(
      String name, String type, boolean required, Schema schema, Scope scope) {
    String annotated = annotated(type, required, schema, scope);
    return required ? name + ": " + annotated : name + ": " + annotated + " = None";
  }

  /** The annotation of an argument: optional arguments accept None. */
  private static String annotated(String type, boolean required, Schema schema, Scope scope) {
    if (required || schema.nullable()) {
      return type;
    }
    return PyTypeRenderer.wrapOptional(type, scope);
  }

  /**
   * The expression that sends a path or query value. Primitives are sent as they are. Any other
   * type, such as an enum, is dumped in JSON mode so the wire form is its value.
   */
  private static String sentValue(
      Schema schema, String type, boolean optional, String py, Scope scope) {
    if (isPrimitive(schema)) {
      return py;
    }
    // The adapter is built for the bare type, which pydantic 2.8's stubs can type under mypy
    // --strict; an optional value is dumped only when it is set.
    String dump = scope.use("TypeAdapter") + "(" + type + ").dump_python(" + py + ", mode='json')";
    return optional ? "None if " + py + " is None else " + dump : dump;
  }

  /** Whether a schema is a primitive or an array of primitives: its value is sent as it is. */
  static boolean isPrimitive(Schema schema) {
    return switch (schema) {
      case PrimitiveSchema p -> true;
      case ArraySchema a -> isPrimitive(a.items());
      default -> false;
    };
  }

  private static Method method(Plan plan, boolean async) {
    String call =
        (async ? "await " : "")
            + "self._client._request("
            + String.join(", ", plan.request())
            + ")";
    List<String> body = new ArrayList<>();
    if (plan.adapter() == null) {
      body.add(call);
    } else {
      body.add("response = " + call);
      body.add("return " + plan.adapter() + ".validate_python(response.json())");
    }
    List<Literal> lines = body.stream().map(Literal::new).toList();
    String signature =
        "self" + (plan.args().isEmpty() ? "" : ", *, " + String.join(", ", plan.args()));
    return new Method(
        async ? "async def " : "def ",
        plan.name(),
        signature,
        plan.returnType(),
        !plan.doc().isEmpty(),
        plan.doc(),
        lines);
  }

  /**
   * A Python expression for the request path. Placeholders become URL-encoded arguments; text is
   * escaped for an f-string when there is an interpolation and for a plain string otherwise. {@code
   * values} maps each path parameter name to the expression that sends its value.
   */
  static String pathExpr(String path, Map<String, String> values, Scope scope) {
    Matcher m = PLACEHOLDER.matcher(path);
    StringBuilder fstring = new StringBuilder();
    boolean interpolated = false;
    int last = 0;
    while (m.find()) {
      fstring.append(fstringText(path.substring(last, m.start())));
      String value = values.get(m.group(1));
      if (value == null) {
        fstring.append(fstringText(m.group()));
      } else {
        interpolated = true;
        scope.use("quote");
        fstring.append("{_quote(str(").append(value).append("), safe='')}");
      }
      last = m.end();
    }
    fstring.append(fstringText(path.substring(last)));
    if (!interpolated) {
      return PyClientView.quote(path);
    }
    return "f\"" + fstring + "\"";
  }

  /** {@code text} escaped for the inside of a double-quoted f-string. */
  private static String fstringText(String text) {
    String quoted = PyClientView.quote(text);
    return quoted.substring(1, quoted.length() - 1).replace("{", "{{").replace("}", "}}");
  }

  private static String imports(Scope scope, PyClientView view) {
    List<String> stdlib = new ArrayList<>();
    List<String> typing = new ArrayList<>(List.of("TYPE_CHECKING"));
    typing.addAll(scope.imports.stream().filter(TYPING::contains).sorted().toList());
    stdlib.add("from typing import " + String.join(", ", typing));
    if (scope.imports.contains("quote")) {
      stdlib.add("from urllib.parse import quote as _quote");
    }
    List<String> pydantic = scope.imports.stream().filter(PYDANTIC::contains).toList();
    List<String> groups = new ArrayList<>();
    groups.add(String.join("\n", stdlib));
    if (!pydantic.isEmpty()) {
      groups.add("from pydantic import " + String.join(", ", pydantic));
    }
    if (!scope.names.isEmpty()) {
      groups.add("from ..models import " + String.join(", ", new TreeSet<>(scope.names)));
    }
    // Aliased, so that a model of the same name as a client class is not shadowed.
    groups.add(
        "if TYPE_CHECKING:\n    from ..client import "
            + view.className()
            + " as _"
            + view.className()
            + ", "
            + view.asyncClassName()
            + " as _"
            + view.asyncClassName());
    return String.join("\n\n", groups);
  }
}
