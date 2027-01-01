package dev.emitkit.gen.csharpsdk;

import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.Operation;
import dev.emitkit.spec.model.ParamLocation;
import dev.emitkit.spec.model.Parameter;
import dev.emitkit.spec.model.RequestBody;
import dev.emitkit.spec.model.Response;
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

/**
 * The resource classes under {@code Resources/}: one {@code {Tag}Api} per tag, holding an async
 * method per operation, sorted by operation id. The client exposes each one as a property. The C#
 * is in {@code resource.cs.mustache}; this class decides the names, the parameters and the values
 * each method sends.
 */
final class CSharpResourceRenderer {

  /**
   * Client members and the types its file names in expressions. A resource property with one gets
   * Api.
   */
  private static final Set<String> CLIENT_MEMBERS =
      Set.of(
          "ApplyCredential",
          "ApplyCredentials",
          "AppendCookie",
          "ArgumentNullException",
          "BasicToken",
          "BuildUrl",
          "Convert",
          "ContentHeaders",
          "CreateRequest",
          "Dispose",
          "Encoding",
          "Equals",
          "Finalize",
          "GetHashCode",
          "GetType",
          "HasCredential",
          "JsonSerializer",
          "MemberwiseClone",
          "ReadBodyAsync",
          "ReferenceEquals",
          "SendAsync",
          "SetHeader",
          "SetQuery",
          "StringComparer",
          "ToString",
          "Transport",
          "Uri");

  /** Header names that OpenAPI says clients ignore. A header parameter with one is not sent. */
  private static final Set<String> IGNORED_HEADERS =
      Set.of("accept", "content-type", "authorization");

  /**
   * Names a method uses for its own locals and the client field, which a parameter may not take.
   */
  private static final Set<String> RESERVED_PARAMETERS =
      Set.of("body", "cancellationToken", "cookies", "headers", "_client");

  private static final Pattern PLACEHOLDER = Pattern.compile("\\{([^}]+)}");
  private static final Pattern JSON_NODE = Pattern.compile("\\bJsonNode\\b");

  /** One resource class: its name, the client property that holds it, and its operations. */
  record Group(String className, String property, List<Operation> operations) {}

  /** One resource class, rendered once the model files are known. */
  record Resource(String className, boolean usesJsonNode, List<MethodView> methods) {}

  /** The values {@code resource.cs.mustache} renders. */
  record ResourceView(
      String namespace,
      String client,
      String className,
      boolean hasModels,
      boolean usesJsonNode,
      List<MethodView> methods) {}

  /**
   * One async method. {@code returnType} is {@code Task} or {@code Task<T?>}, and {@code
   * responseType} is the {@code T?} of the call when there is a response. {@code path} is a C#
   * expression for the path, and {@code body} the argument for the body, {@code null} when none.
   */
  record MethodView(
      String doc,
      String name,
      String returnType,
      boolean hasResponse,
      String responseType,
      String httpMethod,
      String path,
      List<Query> query,
      boolean hasHeaders,
      boolean hasCookies,
      List<Statement> headerStatements,
      List<Statement> cookieStatements,
      List<ParameterView> parameters,
      String body,
      String security) {}

  /** A parameter of a method: its C# type with {@code ?} where it is optional or nullable. */
  record ParameterView(String type, String name, boolean optional) {}

  /** A query pair: the wire name and the value expression. A null value is not sent. */
  record Query(String key, String value) {}

  /**
   * A statement that sends one header or cookie. A guarded statement runs only when {@code guard}
   * is not null.
   */
  record Statement(boolean guarded, String guard, String text) {}

  private CSharpResourceRenderer() {}

  /**
   * The resource classes of the API, in document order of their first operation. Tags whose type
   * names differ only in case share one class, spelled as the first of their tags.
   */
  static List<Group> groups(ApiModel model, String clientName) {
    Map<String, List<Operation>> byType = new LinkedHashMap<>();
    for (Operation op : model.operations()) {
      String key = CSharpNames.typeName(op.tag()).toLowerCase(Locale.ROOT);
      byType.computeIfAbsent(key, k -> new ArrayList<>()).add(op);
    }
    Set<String> properties = new HashSet<>();
    List<Group> groups = new ArrayList<>();
    for (List<Operation> ops : byType.values()) {
      String type = CSharpNames.typeName(ops.get(0).tag());
      String base = CLIENT_MEMBERS.contains(type) || type.equals(clientName) ? type + "Api" : type;
      String property = CSharpNames.unique(base, Set.of(), properties);
      List<Operation> operations =
          ops.stream().sorted(Comparator.comparing(Operation::operationId)).toList();
      groups.add(new Group(type + "Api", property, operations));
    }
    return groups;
  }

  /**
   * The resource classes of the API. Calls {@code types.type} for every type they name, so call
   * this before {@code types.files()}.
   */
  static List<Resource> resources(ApiModel model, CSharpTypeRenderer types, String clientName) {
    List<Resource> resources = new ArrayList<>();
    for (Group group : groups(model, clientName)) {
      Set<String> methodNames = new HashSet<>();
      List<MethodView> methods = new ArrayList<>();
      for (Operation op : group.operations()) {
        methods.add(method(op, types, methodNames));
      }
      boolean usesJsonNode =
          methods.stream()
              .anyMatch(m ->
                  JSON_NODE.matcher(m.returnType()).find()
                      || m.parameters().stream().anyMatch(p -> JSON_NODE.matcher(p.type()).find()));
      resources.add(new Resource(group.className(), usesJsonNode, methods));
    }
    return resources;
  }

  /** The template values of one resource class, once the API's model files are known. */
  static ResourceView view(Resource resource, String namespace, String client, boolean hasModels) {
    return new ResourceView(
        namespace,
        client,
        resource.className(),
        hasModels,
        resource.usesJsonNode(),
        resource.methods());
  }

  private static MethodView method(
      Operation op, CSharpTypeRenderer types, Set<String> methodNames) {
    String base = CSharpNames.typeName(op.operationId());
    String name = CSharpNames.unique(base + "Async", Set.of(), methodNames);
    String verb = op.method().toUpperCase(Locale.ROOT);
    String summary = CSharpNames.oneLine(op.summary() == null ? "" : op.summary());
    String doc = summary.isEmpty() ? CSharpNames.oneLine(verb + " " + op.path()) : summary;

    Set<String> used = new HashSet<>();
    Map<String, String> pathValues = new LinkedHashMap<>();
    List<Query> query = new ArrayList<>();
    List<Statement> headerStatements = new ArrayList<>();
    List<Statement> cookieStatements = new ArrayList<>();
    List<ParameterView> required = new ArrayList<>();
    List<ParameterView> optional = new ArrayList<>();
    RequestBody body = op.requestBody();
    String media = body == null ? "" : mediaType(body.contentType());
    if (body != null && !media.equalsIgnoreCase("application/json") && isJson(media)) {
      headerStatements.add(
          new Statement(
              false,
              null,
              "headers.Add(new(\"Content-Type\", " + CSharpNames.literal(media) + "));"));
    }
    for (Parameter p : params(op)) {
      String param = paramName(p.name(), used);
      boolean isPath = p.in() == ParamLocation.PATH;
      String raw = types.type(p.schema(), base + CSharpNames.typeName(p.name()));
      boolean isRequired = p.required() || isPath;
      boolean nullable = !isPath && (!isRequired || types.nullable(p.schema()));
      ParameterView declared = new ParameterView(raw + (nullable ? "?" : ""), param, !isRequired);
      if (isRequired) {
        required.add(declared);
      } else {
        optional.add(declared);
      }
      boolean text = raw.equals("string");
      String value = text ? param : "Transport.Format(" + param + ")";
      switch (p.in()) {
        case PATH -> pathValues.put(p.name(), "Uri.EscapeDataString(" + value + ")");
        case QUERY ->
            query.add(
                new Query(
                    CSharpNames.literal(p.name()),
                    nullable && !text ? param + " is null ? null : " + value : value));
        case HEADER ->
            headerStatements.add(
                new Statement(
                    nullable,
                    param,
                    "headers.Add(new(" + CSharpNames.literal(p.name()) + ", " + value + "));"));
        case COOKIE ->
            cookieStatements.add(
                new Statement(
                    nullable,
                    param,
                    "cookies.Add("
                        + CSharpNames.literal(p.name() + "=")
                        + " + Uri.EscapeDataString("
                        + value
                        + "));"));
      }
    }

    // C# wants the required parameters first, so a required body follows them and an optional one
    // leads the optional parameters. Only a JSON body is sent; any other has no parameter.
    List<ParameterView> parameters = new ArrayList<>(required);
    String bodyArgument = "null";
    if (body != null && isJson(media)) {
      String bodyType = types.type(body.schema(), base + "Request");
      boolean nullable = !body.required() || types.nullable(body.schema());
      parameters.add(new ParameterView(bodyType + (nullable ? "?" : ""), "body", !body.required()));
      bodyArgument = "body";
    }
    parameters.addAll(optional);

    Response response = successResponse(op);
    String responseType = null;
    String returnType = "Task";
    if (response != null) {
      responseType = types.type(response.schema(), base + "Response") + "?";
      returnType = "Task<" + responseType + ">";
    }
    boolean hasHeaders = !headerStatements.isEmpty() || !cookieStatements.isEmpty();
    return new MethodView(
        doc,
        name,
        returnType,
        response != null,
        responseType,
        Character.toUpperCase(verb.charAt(0)) + verb.substring(1).toLowerCase(Locale.ROOT),
        pathExpression(op.path(), pathValues),
        query,
        hasHeaders,
        !cookieStatements.isEmpty(),
        headerStatements,
        cookieStatements,
        parameters,
        bodyArgument,
        CSharpClientView.securityLiteral(op.securityRequirements()));
  }

  /** The parameters that are sent. A repeated (location, name) keeps its first declaration. */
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

  /**
   * The C# name of a parameter: its member name with the first letter lower-cased, made unique
   * among the parameters and the names the method uses, with {@code @} in front of a keyword.
   */
  private static String paramName(String raw, Set<String> used) {
    String member = CSharpNames.memberName(raw);
    String name =
        CSharpNames.unique(
            Character.toLowerCase(member.charAt(0)) + member.substring(1),
            RESERVED_PARAMETERS,
            used);
    return CSharpNames.isKeyword(name) ? "@" + name : name;
  }

  /**
   * The C# expression for a path: a plain literal, or an interpolated string whose holes are the
   * encoded parameter values. An undeclared placeholder is an error.
   */
  private static String pathExpression(String path, Map<String, String> values) {
    Matcher matcher = PLACEHOLDER.matcher(path);
    StringBuilder text = new StringBuilder();
    boolean holes = false;
    int from = 0;
    while (matcher.find()) {
      text.append(CSharpNames.interpolatedText(path.substring(from, matcher.start())));
      String value = values.get(matcher.group(1));
      if (value == null) {
        throw new IllegalArgumentException(
            "path parameter " + matcher.group(1) + " of " + path + " is not declared");
      }
      text.append('{').append(value).append('}');
      holes = true;
      from = matcher.end();
    }
    text.append(CSharpNames.interpolatedText(path.substring(from)));
    return holes ? "$\"" + text + "\"" : CSharpNames.literal(path);
  }

  /** The 2xx response that carries a body, the first in document order, or null. */
  private static Response successResponse(Operation op) {
    return op.responses().values().stream()
        .filter(r -> r.status().startsWith("2") && r.schema() != null)
        .findFirst()
        .orElse(null);
  }

  /** The media type of a content type: its part before any parameter, trimmed. */
  private static String mediaType(String contentType) {
    return contentType.split(";", 2)[0].strip();
  }

  /**
   * Whether a media type is JSON: {@code application/json} or a {@code +json} type, in any case.
   */
  private static boolean isJson(String mediaType) {
    String lower = mediaType.toLowerCase(Locale.ROOT);
    return lower.equals("application/json") || lower.endsWith("+json");
  }
}
