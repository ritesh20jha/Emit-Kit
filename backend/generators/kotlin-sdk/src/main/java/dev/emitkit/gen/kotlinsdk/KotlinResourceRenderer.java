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
import dev.emitkit.spec.model.RefSchema;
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

  private static final String ENCODE_PATH_PART = "io.ktor.http.encodeURLPathPart";
  private static final String CONTENT_TYPE = "io.ktor.http.ContentType";

  /** The function in transport.kt that gives the wire text of a parameter of any type. */
  private static final String WIRE_TEXT = "wireText";

  private static final Pattern PLACEHOLDER = Pattern.compile("\\{([^}]+)}");

  /**
   * Client members that a resource property may not take, so a tag with one of these gets Api. The
   * last one is the top-level sdkJson, which send uses, and which a member would shadow.
   */
  private static final Set<String> CLIENT_MEMBERS =
      Set.of("config", "http", "ownsHttp", "close", "sdkJson");

  /** Names the generated bodies use, which a parameter may not take. */
  private static final Set<String> RESERVED_PARAMETERS =
      Set.of("body", "client", "cookieHeader", "emptyList", "listOf", "response", WIRE_TEXT);

  /**
   * Names a function of a resource class may not take: those of Any, and the ones its bodies use.
   */
  private static final Set<String> RESERVED_FUNCTIONS =
      Set.of("equals", "hashCode", "toString", "cookieHeader", "emptyList", "listOf", WIRE_TEXT);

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
   * they are written one to a line. {@code responseType} is null when there is no response, and
   * {@code decoder} is the function of transport.kt that reads the response into it. {@code
   * typeArgument} is the type argument of the send call: {@code <Unit>} for no body, {@code <T>}
   * for a body that kotlinx must write as the union T, and empty otherwise. {@code nest} is the
   * indentation that a call gets after {@code val response =}, four spaces when there is a response
   * and none otherwise. {@code path} is Kotlin source for the path, {@code security} for the
   * security requirements, and {@code body} is the body argument, {@code null} when there is none.
   * {@code contentType} is Kotlin source for a body's content type other than JSON, or null. {@code
   * last} marks the final function of the class.
   */
  record Method(
      String name,
      boolean multiline,
      List<Param> params,
      String responseType,
      String decoder,
      String typeArgument,
      String nest,
      String httpMethod,
      String path,
      boolean hasQuery,
      List<Entry> query,
      boolean hasHeaders,
      List<Entry> headers,
      String security,
      String body,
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

  /**
   * The parameters of one operation, sorted by where they go. {@code pathValues} maps each path
   * placeholder to the Kotlin source of its value. Cookie parameters are already folded into the
   * headers.
   */
  private record Sent(
      List<Param> pathParams,
      List<Param> required,
      List<Param> optional,
      List<Entry> query,
      List<Entry> headers,
      Map<String, String> pathValues) {}

  /**
   * The body argument of an operation: its parameter, or null; its argument text; its content type,
   * or null; and the Kotlin type it is sent as when that is a sealed union, or null.
   */
  private record BodyArg(Param param, String arg, String contentType, String sendType) {}

  private KotlinResourceRenderer() {}

  /** The name of the resource class of a tag. */
  static String className(String tag) {
    return KotlinNames.typeName(tag) + "Api";
  }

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
      groups.add(new Group(className(tag), property, sorted));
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
    Sent sent = sent(op, file, base);
    BodyArg body = body(op, file, base);
    List<Param> signature = signature(sent, body);

    String responseType = null;
    String decoder = "decode";
    Response response = successResponse(op);
    if (response != null) {
      // A 2xx response with no body next to one with a body: the result is null when the body is
      // empty.
      boolean empty = hasEmptySuccess(op);
      var typed = file.types().typed(response.schema(), base + "Response", file.imports());
      responseType = new KotlinTypeRenderer.Typed(typed.name(), typed.nullable() || empty).text();
      decoder = empty ? "decodeOrNull" : "decode";
      file.imports().add(file.packageName() + "." + decoder);
    }
    String typeArgument =
        body.param() == null
            ? "<Unit>"
            : body.sendType() == null ? "" : "<" + body.sendType() + ">";
    return new Method(
        name,
        signature.size() > 1,
        signature,
        responseType,
        decoder,
        typeArgument,
        responseType == null ? "" : "    ",
        httpMethod(op.method()),
        pathExpression(op.path(), sent.pathValues()),
        !sent.query().isEmpty(),
        sent.query(),
        !sent.headers().isEmpty(),
        sent.headers(),
        securityLiteral(op.securityRequirements()),
        body.arg(),
        body.contentType(),
        last);
  }

  /**
   * The parameters of an operation with the text that each one sends. The parameters are the ones
   * that {@link SentRequest} sends.
   */
  private static Sent sent(Operation op, FileCtx file, String base) {
    Set<String> used = new HashSet<>(RESERVED_PARAMETERS);
    var sent =
        new Sent(
            new ArrayList<>(),
            new ArrayList<>(),
            new ArrayList<>(),
            new ArrayList<>(),
            new ArrayList<>(),
            new LinkedHashMap<>());
    List<Entry> cookies = new ArrayList<>();
    for (Parameter p : SentRequest.parameters(op)) {
      boolean isPath = p.in() == ParamLocation.PATH;
      boolean isRequired = p.required() || isPath;
      String param = KotlinNames.unique(KotlinNames.memberName(p.name()), used);
      var typed =
          file.types().typed(p.schema(), base + KotlinNames.typeName(p.name()), file.imports());
      // A path parameter is always given and never null, whatever its schema says.
      boolean nullable = !isPath && (!isRequired || typed.nullable());
      String type = new KotlinTypeRenderer.Typed(typed.name(), nullable).text();
      if (isPath) {
        sent.pathValues()
            .put(p.name(), wire(file, p.schema(), param, false) + ".encodeURLPathPart()");
        file.imports().add(ENCODE_PATH_PART);
        sent.pathParams().add(new Param(param, type, false));
        continue;
      }
      Entry entry =
          new Entry(KotlinNames.literal(p.name()), wire(file, p.schema(), param, nullable));
      if (p.in() == ParamLocation.QUERY) {
        sent.query().add(entry);
      } else if (p.in() == ParamLocation.HEADER) {
        sent.headers().add(entry);
      } else {
        cookies.add(entry);
      }
      (isRequired ? sent.required() : sent.optional()).add(new Param(param, type, !isRequired));
    }
    if (!cookies.isEmpty()) {
      // All cookies share one Cookie header, and a header whose cookies are all unset is not sent.
      String pairs =
          cookies.stream().map(c -> c.key() + " to " + c.value()).collect(Collectors.joining(", "));
      sent.headers().add(new Entry(KotlinNames.literal("Cookie"), "cookieHeader(" + pairs + ")"));
      file.imports().add(file.packageName() + ".cookieHeader");
    }
    return sent;
  }

  /**
   * The body argument of an operation. Only a JSON body has a parameter, and the rest send null.
   */
  private static BodyArg body(Operation op, FileCtx file, String base) {
    RequestBody body = SentRequest.jsonBody(op);
    if (body == null) {
      return new BodyArg(null, "null", null, null);
    }
    String media = SentRequest.mediaType(body.contentType());
    var typed = file.types().typed(body.schema(), base + "Request", file.imports());
    Param param =
        new Param(
            "body",
            new KotlinTypeRenderer.Typed(typed.name(), !body.required()).text(),
            !body.required());
    String contentType = null;
    if (!media.equalsIgnoreCase("application/json")) {
      contentType = "ContentType.parse(" + KotlinNames.literal(media) + ")";
      file.imports().add(CONTENT_TYPE);
    }
    return new BodyArg(param, "body", contentType, sealedSendType(file, body.schema()));
  }

  /**
   * The Kotlin type that a body is sent as when it is an option of a sealed union, or a list of
   * them, so that kotlinx writes the discriminator; null otherwise. The first union in document
   * order is named, since R3 makes the value and discriminator agree across sealed unions.
   */
  private static String sealedSendType(FileCtx file, Schema body) {
    Schema items = listItems(file.schemas(), body);
    String option = sealedOption(file, items != null ? items : body);
    if (option == null) {
      return null;
    }
    String union = file.types().membershipOf(option).orElseThrow().unions().get(0);
    String name = file.types().type(new RefSchema(union, false, null), "", file.imports());
    if (items == null) {
      return name;
    }
    return "List<" + new KotlinTypeRenderer.Typed(name, file.types().nullable(items)).text() + ">";
  }

  /** The items of a body that is a list, through alias refs and one-part allOfs, else null. */
  private static Schema listItems(KotlinSchemas schemas, Schema body) {
    Schema current = body;
    Set<String> seen = new HashSet<>();
    while (KotlinSchemas.unwrap(current) instanceof RefSchema ref && seen.add(ref.name())) {
      current = schemas.find(ref.name());
    }
    return KotlinSchemas.unwrap(current) instanceof ArraySchema array ? array.items() : null;
  }

  /**
   * The class of a schema when it is a sealed option, directly or through alias refs, else null.
   */
  private static String sealedOption(FileCtx file, Schema schema) {
    if (KotlinSchemas.unwrap(schema) instanceof RefSchema ref) {
      String cls = file.schemas().classOf(ref.name());
      if (cls != null && file.types().membershipOf(cls).isPresent()) {
        return cls;
      }
    }
    return null;
  }

  /**
   * The signature: the path parameters, the required parameters, a required body, then the optional
   * ones, with an optional body first among them.
   */
  private static List<Param> signature(Sent sent, BodyArg body) {
    List<Param> signature = new ArrayList<>(sent.pathParams());
    signature.addAll(sent.required());
    List<Param> tail = new ArrayList<>();
    if (body.param() != null) {
      if (body.param().optional()) {
        tail.add(body.param());
      } else {
        signature.add(body.param());
      }
    }
    tail.addAll(sent.optional());
    signature.addAll(tail);
    return signature;
  }

  /**
   * The Kotlin source of a String that sends {@code value} as its wire text. A string is sent as it
   * is, an enum or other scalar by its {@code toString}, which an enum overrides with its wire
   * value, and a list of non-null scalars or enums by its items joined with commas. Anything else,
   * including a list of nullable items, a nested list, an object or a recursive alias, is sent by
   * {@code wireText}, which works at run time. {@code value} is nullable when {@code nullable}, and
   * then the text is nullable too.
   */
  private static String wire(FileCtx file, Schema schema, String value, boolean nullable) {
    Schema target = file.schemas().resolve(schema);
    String safe = nullable ? "?" : "";
    if (target instanceof ArraySchema array && plainItems(file, array.items())) {
      return value + safe + ".joinToString(\",\")";
    }
    if (target instanceof PrimitiveSchema p && p.type() == PrimitiveType.STRING) {
      return value;
    }
    if (target instanceof PrimitiveSchema || target instanceof EnumSchema) {
      return value + safe + ".toString()";
    }
    file.imports().add(file.packageName() + "." + WIRE_TEXT);
    return nullable ? value + "?.let { " + WIRE_TEXT + "(it) }" : WIRE_TEXT + "(" + value + ")";
  }

  /**
   * Whether the items of an array are non-null scalars or enums. Only the items are resolved, one
   * level, so a recursive alias does not recurse here.
   */
  private static boolean plainItems(FileCtx file, Schema items) {
    Schema target = file.schemas().resolve(items);
    boolean scalar = target instanceof PrimitiveSchema || target instanceof EnumSchema;
    return scalar && !file.types().nullable(items);
  }

  /**
   * The Kotlin string for a path: its literal text, and each {@code {name}} replaced by its value
   * in a template. A placeholder with no parameter is an error.
   */
  private static String pathExpression(String path, Map<String, String> values) {
    Matcher matcher = PLACEHOLDER.matcher(path);
    StringBuilder text = new StringBuilder();
    int from = 0;
    while (matcher.find()) {
      text.append(KotlinNames.templateText(path.substring(from, matcher.start())));
      String name = matcher.group(1);
      String value = values.get(name);
      if (value == null) {
        throw new IllegalArgumentException(
            "path parameter " + name + " of " + path + " is not declared");
      }
      text.append("${").append(value).append('}');
      from = matcher.end();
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

  /** The 2xx response that carries a body, the first in document order, or null. */
  private static Response successResponse(Operation op) {
    return op.responses().values().stream()
        .filter(r -> r.status().startsWith("2") && r.schema() != null)
        .findFirst()
        .orElse(null);
  }

  /** Whether an operation has a 2xx response with no body. */
  private static boolean hasEmptySuccess(Operation op) {
    return op.responses().values().stream()
        .anyMatch(r -> r.status().startsWith("2") && r.schema() == null);
  }
}
