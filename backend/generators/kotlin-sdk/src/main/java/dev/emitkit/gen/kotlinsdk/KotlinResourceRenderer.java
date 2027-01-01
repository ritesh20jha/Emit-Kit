package dev.emitkit.gen.kotlinsdk;

import dev.emitkit.gen.core.Templates;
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
import java.util.ArrayList;
import java.util.Comparator;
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

/**
 * The resource classes under {@code resources/}: one {@code {Tag}Api} per tag, with a suspend
 * function per operation, sorted by operation id. This class decides the names, the parameters and
 * the text each function sends; {@code resource.kt.mustache} holds the Kotlin.
 */
final class KotlinResourceRenderer {

  /** The import of the function that encodes an object to JSON text with {@code sdkJson}. */
  private static final String KOTLINX_ENCODE = "kotlinx.serialization.encodeToString";

  private static final String ENCODE_PATH_PART = "io.ktor.http.encodeURLPathPart";
  private static final Pattern PLACEHOLDER = Pattern.compile("\\{([^}]+)}");

  /** Header names that OpenAPI says clients ignore. A header parameter with one is not sent. */
  private static final Set<String> IGNORED_HEADERS =
      Set.of("accept", "content-type", "authorization");

  /** Client members that a resource property may not take, so a tag with one of these gets Api. */
  private static final Set<String> CLIENT_MEMBERS = Set.of("config", "http", "ownsHttp", "close");

  /** Names the generated bodies use, which a parameter may not take. */
  private static final Set<String> RESERVED_PARAMETERS =
      Set.of("body", "client", "cookieHeader", "emptyList", "listOf", "response", "sdkJson");

  /**
   * Names a function of a resource class may not take: those of Any, and the ones its bodies use.
   */
  private static final Set<String> RESERVED_FUNCTIONS =
      Set.of("equals", "hashCode", "toString", "cookieHeader", "emptyList", "listOf", "sdkJson");

  /** A resource class: its name, the client property that holds it, and its operations. */
  record Group(String className, String property, List<Operation> operations) {}

  /** A resource file: the name of its class and its full text. */
  record ResourceFile(String name, String content) {}

  /** The values {@code resource.kt.mustache} renders for one resource class. */
  record ResourceView(
      String packageName,
      List<String> imports,
      String className,
      String client,
      List<Method> methods) {}

  /**
   * One suspend function. {@code params} are in signature order, and {@code multiline} says whether
   * they are written one to a line. {@code responseType} is null when there is no response. {@code
   * path} is Kotlin source for the path, {@code security} for the security requirements, and {@code
   * body} is the body argument, {@code null} when there is none. {@code contentType} is Kotlin
   * source for a body's content type other than JSON, or null. {@code last} marks the final
   * function of the class.
   */
  record Method(
      String name,
      boolean multiline,
      List<Param> params,
      String responseType,
      String httpMethod,
      String path,
      boolean hasQuery,
      List<Entry> query,
      boolean hasHeaders,
      List<Entry> headers,
      String security,
      String body,
      boolean nullBody,
      String contentType,
      boolean last) {}

  /** A parameter: its Kotlin name and type, and whether it is optional and defaults to null. */
  record Param(String name, String type, boolean optional) {}

  /**
   * A query or header pair: the wire name as a Kotlin literal, and the Kotlin source of its value,
   * which is null when the value is not sent.
   */
  record Entry(String key, String value) {}

  /** What the function bodies of one file need: the types and the imports that it adds to. */
  private record FileCtx(
      KotlinTypeRenderer types, KotlinSchemas schemas, String packageName, Set<String> imports) {}

  private KotlinResourceRenderer() {}

  /**
   * The resource classes of the API, in order of first appearance. Tags whose type names differ
   * only in case share one class, named after the first of them.
   */
  static List<Group> groups(ApiModel model) {
    Map<String, List<Operation>> byKey = new LinkedHashMap<>();
    for (Operation op : model.operations()) {
      String key = KotlinNames.typeName(op.tag()).toLowerCase(Locale.ROOT);
      byKey.computeIfAbsent(key, k -> new ArrayList<>()).add(op);
    }
    Set<String> properties = new HashSet<>();
    List<Group> groups = new ArrayList<>();
    for (List<Operation> ops : byKey.values()) {
      String tag = ops.get(0).tag();
      String property = KotlinNames.unique(propertyBase(tag), properties);
      List<Operation> sorted =
          ops.stream().sorted(Comparator.comparing(Operation::operationId)).toList();
      groups.add(new Group(KotlinNames.typeName(tag) + "Api", property, sorted));
    }
    return groups;
  }

  /**
   * The client property of a tag: its member name, with Api when that would collide with a member
   * of the client.
   */
  private static String propertyBase(String tag) {
    String member = KotlinNames.memberName(tag);
    return CLIENT_MEMBERS.contains(member) ? member + "Api" : member;
  }

  /**
   * The resource files, one per group. Every inline type that a function names is rendered through
   * {@code types}, so call this before {@code types.files()}.
   */
  static List<ResourceFile> files(
      ApiModel model,
      String packageName,
      String clientName,
      KotlinTypeRenderer types,
      Templates templates) {
    KotlinSchemas schemas = new KotlinSchemas(model.schemas());
    List<ResourceFile> files = new ArrayList<>();
    for (Group group : groups(model)) {
      Set<String> imports = new TreeSet<>();
      imports.add(packageName + "." + clientName);
      imports.add(packageName + ".send");
      imports.add("io.ktor.http.HttpMethod");
      var file = new FileCtx(types, schemas, packageName, imports);
      Set<String> names = new HashSet<>(RESERVED_FUNCTIONS);
      List<Method> methods = new ArrayList<>();
      List<Operation> ops = group.operations();
      for (int i = 0; i < ops.size(); i++) {
        methods.add(method(ops.get(i), file, names, i == ops.size() - 1));
      }
      var view =
          new ResourceView(
              packageName + ".resources",
              List.copyOf(imports),
              group.className(),
              clientName,
              methods);
      files.add(new ResourceFile(group.className(), templates.render("resource.kt", view)));
    }
    return files;
  }

  private static Method method(Operation op, FileCtx file, Set<String> names, boolean last) {
    String base = KotlinNames.typeName(op.operationId());
    String name = KotlinNames.unique(KotlinNames.memberName(op.operationId()), names);
    Set<String> used = new HashSet<>(RESERVED_PARAMETERS);
    List<Param> pathParams = new ArrayList<>();
    List<Param> required = new ArrayList<>();
    List<Param> optional = new ArrayList<>();
    Map<String, String> pathValues = new LinkedHashMap<>();
    List<Entry> query = new ArrayList<>();
    List<Entry> headers = new ArrayList<>();
    List<Entry> cookies = new ArrayList<>();
    for (Parameter p : params(op)) {
      boolean isPath = p.in() == ParamLocation.PATH;
      boolean isRequired = p.required() || isPath;
      String param = KotlinNames.unique(KotlinNames.memberName(p.name()), used);
      var typed =
          file.types().typed(p.schema(), base + KotlinNames.typeName(p.name()), file.imports());
      // A path parameter is always given and never null, whatever its schema says.
      boolean nullable = !isPath && (!isRequired || typed.nullable());
      String type = new KotlinTypeRenderer.Typed(typed.name(), nullable).text();
      if (isPath) {
        pathValues.put(p.name(), wire(file, p.schema(), param, false) + ".encodeURLPathPart()");
        file.imports().add(ENCODE_PATH_PART);
        pathParams.add(new Param(param, type, false));
        continue;
      }
      Entry entry =
          new Entry(KotlinNames.literal(p.name()), wire(file, p.schema(), param, nullable));
      if (p.in() == ParamLocation.QUERY) {
        query.add(entry);
      } else if (p.in() == ParamLocation.HEADER) {
        headers.add(entry);
      } else {
        cookies.add(entry);
      }
      (isRequired ? required : optional).add(new Param(param, type, !isRequired));
    }
    if (!cookies.isEmpty()) {
      // All cookies share one Cookie header, and a header whose cookies are all unset is not sent.
      String pairs =
          cookies.stream().map(c -> c.key() + " to " + c.value()).collect(Collectors.joining(", "));
      headers.add(new Entry(KotlinNames.literal("Cookie"), "cookieHeader(" + pairs + ")"));
      file.imports().add(file.packageName() + ".cookieHeader");
    }

    RequestBody body = op.requestBody();
    String media = body == null ? "" : mediaType(body.contentType());
    Param bodyParam = null;
    String bodyArg = "null";
    String contentType = null;
    if (body != null && isJson(media)) {
      boolean bodyRequired = body.required();
      var typed = file.types().typed(body.schema(), base + "Request", file.imports());
      bodyParam =
          new Param(
              "body",
              new KotlinTypeRenderer.Typed(typed.name(), !bodyRequired).text(),
              !bodyRequired);
      bodyArg = "body";
      if (!media.equalsIgnoreCase("application/json")) {
        contentType = "ContentType.parse(" + KotlinNames.literal(media) + ")";
        file.imports().add("io.ktor.http.ContentType");
      }
    }

    // A required body follows the required parameters. An optional body leads the optional ones.
    List<Param> signature = new ArrayList<>(pathParams);
    signature.addAll(required);
    List<Param> tail = new ArrayList<>();
    if (bodyParam != null) {
      if (body.required()) {
        signature.add(bodyParam);
      } else {
        tail.add(bodyParam);
      }
    }
    tail.addAll(optional);
    signature.addAll(tail);

    Response response = successResponse(op);
    String responseType = null;
    if (response != null) {
      responseType =
          file.types().typed(response.schema(), base + "Response", file.imports()).text();
      file.imports().add(file.packageName() + ".decode");
    }
    return new Method(
        name,
        signature.size() > 1,
        signature,
        responseType,
        httpMethod(op.method()),
        pathExpression(op.path(), pathValues),
        !query.isEmpty(),
        query,
        !headers.isEmpty(),
        headers,
        securityLiteral(op.securityRequirements()),
        bodyArg,
        bodyParam == null,
        contentType,
        last);
  }

  /**
   * The Kotlin source of a String that sends {@code value} as its wire text, for a value of {@code
   * schema}: a string as it is, an array as its items joined by commas, and anything else by its
   * {@code toString}, which an enum overrides with its wire value. An object is encoded as JSON.
   * {@code value} is nullable when {@code nullable}, and then the text is nullable too.
   */
  private static String wire(FileCtx file, Schema schema, String value, boolean nullable) {
    Schema target = file.schemas().resolve(schema);
    String safe = nullable ? "?" : "";
    if (target instanceof ArraySchema array) {
      String item = wire(file, array.items(), "it", false);
      boolean plainItem = item.equals("it") || item.equals("it.toString()");
      String join = "joinToString(\",\")" + (plainItem ? "" : " { " + item + " }");
      return value + safe + "." + join;
    }
    if (target instanceof PrimitiveSchema p && p.type() == PrimitiveType.STRING) {
      return value;
    }
    if (target instanceof PrimitiveSchema || target instanceof EnumSchema) {
      return value + safe + ".toString()";
    }
    file.imports().add(file.packageName() + ".sdkJson");
    file.imports().add(KOTLINX_ENCODE);
    return nullable
        ? value + "?.let { sdkJson.encodeToString(it) }"
        : "sdkJson.encodeToString(" + value + ")";
  }

  /**
   * The Kotlin string for a path: its literal text, and each {@code {name}} replaced by its value
   * in a template. A placeholder with no parameter, or a parameter the path does not use, is an
   * error.
   */
  private static String pathExpression(String path, Map<String, String> values) {
    Matcher matcher = PLACEHOLDER.matcher(path);
    StringBuilder text = new StringBuilder();
    Set<String> found = new HashSet<>();
    int from = 0;
    while (matcher.find()) {
      text.append(KotlinNames.templateText(path.substring(from, matcher.start())));
      String name = matcher.group(1);
      String value = values.get(name);
      if (value == null) {
        throw new IllegalArgumentException(
            "path parameter " + name + " of " + path + " is not declared");
      }
      found.add(name);
      text.append("${").append(value).append('}');
      from = matcher.end();
    }
    for (String name : values.keySet()) {
      if (!found.contains(name)) {
        throw new IllegalArgumentException("path parameter " + name + " is not in " + path);
      }
    }
    text.append(KotlinNames.templateText(path.substring(from)));
    return "\"" + text + "\"";
  }

  /** The HttpMethod that sends an operation: a constant, or parsed when Ktor has no constant. */
  private static String httpMethod(String method) {
    String upper = method.toUpperCase(Locale.ROOT);
    return switch (upper) {
      case "GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS" ->
          "HttpMethod." + upper.charAt(0) + upper.substring(1).toLowerCase(Locale.ROOT);
      default -> "HttpMethod.parse(" + KotlinNames.literal(upper) + ")";
    };
  }

  /**
   * The security requirement as a list of alternatives, each a list of scheme names. No requirement
   * is {@code emptyList()}, and an alternative with no scheme is {@code emptyList()} too.
   */
  static String securityLiteral(List<List<String>> requirements) {
    if (requirements.isEmpty()) {
      return "emptyList()";
    }
    return requirements.stream()
        .map(alternative ->
            alternative.isEmpty()
                ? "emptyList()"
                : "listOf("
                    + alternative.stream()
                        .map(KotlinNames::literal)
                        .collect(Collectors.joining(", "))
                    + ")")
        .collect(Collectors.joining(", ", "listOf(", ")"));
  }

  /**
   * The parameters that are sent. Header parameters that OpenAPI says clients ignore are dropped,
   * and a repeated name in one location keeps its first declaration.
   */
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
