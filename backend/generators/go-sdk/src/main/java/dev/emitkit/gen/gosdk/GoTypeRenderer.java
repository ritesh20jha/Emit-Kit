package dev.emitkit.gen.gosdk;

import dev.emitkit.spec.model.AllOfSchema;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.ArraySchema;
import dev.emitkit.spec.model.EnumSchema;
import dev.emitkit.spec.model.ObjectSchema;
import dev.emitkit.spec.model.OneOfSchema;
import dev.emitkit.spec.model.PrimitiveSchema;
import dev.emitkit.spec.model.PrimitiveType;
import dev.emitkit.spec.model.RefSchema;
import dev.emitkit.spec.model.Schema;
import dev.emitkit.spec.naming.Language;
import dev.emitkit.spec.naming.NameStrategy;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiFunction;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Go types for an API's schemas, and the declarations of models.go. Every top-level schema is
 * declared under its Go name: a struct, a typed enum, or an alias. An inline object or enum is
 * declared under a name built from its owner, right after the owner. Services reuse {@link
 * #goType}, {@link #fieldType} and {@link #claimName} for the types they declare, so models.go must
 * be rendered before they claim names.
 */
final class GoTypeRenderer {

  private static final String ENCODING_JSON = "encoding/json";
  private static final String TIME = "time";
  private static final String MODEL = "Model";
  private static final Pattern BAD_JSON_NAME = Pattern.compile("[,\"\\\\`\\p{Cc}]");

  /** What a schema resolves to, which decides its Go type and how a property holds it. */
  enum Shape {
    SCALAR,
    ENUM,
    ARRAY,
    MAP,
    STRUCT,
    /** {@code json.RawMessage}: a free-form object or a oneOf. */
    RAW
  }

  /** The declarations and imports one Go file collects. A nested declaration follows its owner. */
  static final class Scope {
    final Set<String> imports = new TreeSet<>();
    final List<String> declarations = new ArrayList<>();
  }

  /** The values models.go.mustache renders. {@code body} has no trailing newline. */
  record ModelsView(
      String packageName, boolean hasImports, List<String> imports, boolean hasBody, String body) {}

  /** Properties of an object schema, with allOf parts merged in. */
  private record Props(Map<String, Schema> properties, Set<String> required) {}

  private final Map<String, Schema> schemas;
  private final NameStrategy go = NameStrategy.forLanguage(Language.GO);

  /** Every package-level name chosen so far. Compared case-sensitively. */
  private final Set<String> taken = new HashSet<>();

  /** Schema name to the Go type name it is declared under. */
  private final Map<String, String> typeNames = new LinkedHashMap<>();

  /** Seeds the names the client file declares, then claims the top-level schema names. */
  GoTypeRenderer(ApiModel model, GoClientView view) {
    this.schemas = model.schemas();
    String client = view.clientName();
    taken.addAll(
        List.of(
            "Option",
            "RequestEditor",
            "APIError",
            client,
            "New" + client,
            "WithBaseURL",
            "WithHTTPClient",
            "WithHeader",
            "WithRequestEditor"));
    view.securityOptions().forEach(option -> taken.add(option.option()));
    for (String raw : schemas.keySet()) {
      typeNames.put(raw, claimName(go.type(raw), MODEL));
    }
  }

  /** Renders every top-level schema, in schema order. Call once: it claims the inline names. */
  ModelsView models(String packageName) {
    List<String> blocks = new ArrayList<>();
    Scope root = new Scope();
    for (var entry : schemas.entrySet()) {
      Scope scope = new Scope();
      blocks.add(topLevel(typeNames.get(entry.getKey()), entry.getValue(), scope));
      blocks.addAll(scope.declarations);
      root.imports.addAll(scope.imports);
    }
    List<String> imports = List.copyOf(root.imports);
    String body = String.join("\n\n", blocks);
    return new ModelsView(packageName, !imports.isEmpty(), imports, !body.isEmpty(), body);
  }

  /**
   * Claims a package-level name: {@code base}, or {@code base} with {@code suffix} appended again
   * and again until one is free. Used for the names of services ({@code Service}) and options
   * ({@code Options}) as well as models.
   */
  String claimName(String base, String suffix) {
    String name = base;
    while (!taken.add(name)) {
      name += suffix;
    }
    return name;
  }

  /**
   * The Go type of {@code schema}, as a type expression. An inline object, enum or oneOf is
   * declared in {@code scope} under a name claimed from {@code hint}; the element of an array or
   * map keeps the hint.
   */
  String goType(Schema schema, String hint, Scope scope) {
    if (isRecord(schema)) {
      return inline(hint, scope, (name, child) -> structText(name, schema, child));
    }
    return switch (schema) {
      case PrimitiveSchema p -> scalar(p, scope);
      case EnumSchema e -> inline(hint, scope, (name, child) -> enumText(name, e));
      case RefSchema r -> typeName(r.name());
      case ArraySchema a -> "[]" + goType(a.items(), hint, scope);
      case ObjectSchema o ->
          o.additionalProperties() == null
              ? raw(scope)
              : "map[string]" + goType(o.additionalProperties(), hint, scope);
      case AllOfSchema a ->
          a.parts().size() == 1 ? goType(a.parts().get(0), hint, scope) : raw(scope);
      case OneOfSchema u -> raw(scope);
    };
  }

  /**
   * The Go type of a struct field or optional parameter: a pointer, unless the schema is required
   * and not nullable, or already nilable (an array, a map or raw JSON).
   */
  String fieldType(Schema schema, boolean required, String hint, Scope scope) {
    String type = goType(schema, hint, scope);
    boolean value = (required && !nullable(schema)) || nilable(schema);
    return value ? type : "*" + type;
  }

  /** How a schema resolves through references and single-part allOf wrappers. */
  Shape shape(Schema schema) {
    Schema resolved = chain(schema).getLast();
    return switch (resolved) {
      case PrimitiveSchema p -> Shape.SCALAR;
      case EnumSchema e -> Shape.ENUM;
      case ArraySchema a -> Shape.ARRAY;
      case ObjectSchema o ->
          isRecord(o) ? Shape.STRUCT : o.additionalProperties() == null ? Shape.RAW : Shape.MAP;
      case AllOfSchema a -> isRecord(a) ? Shape.STRUCT : Shape.RAW;
      case OneOfSchema u -> Shape.RAW;
      case RefSchema r -> throw new IllegalStateException("unresolved reference " + r.name());
    };
  }

  /** Whether the schema, or anything it resolves through, is nullable. */
  boolean nullable(Schema schema) {
    return chain(schema).stream().anyMatch(Schema::nullable);
  }

  /** Whether the Go type of the schema is already nilable: an array, a map or raw JSON. */
  boolean nilable(Schema schema) {
    Shape shape = shape(schema);
    return shape == Shape.ARRAY || shape == Shape.MAP || shape == Shape.RAW;
  }

  /**
   * Claims {@code name} in {@code names}, or {@code name_2}, {@code name_3}, ... when it is taken.
   */
  static String claimNumbered(String base, Set<String> names) {
    String name = base;
    for (int n = 2; !names.add(name); n++) {
      name = base + "_" + n;
    }
    return name;
  }

  /** The declaration of a top-level schema. Its inline types are added to {@code scope}. */
  private String topLevel(String name, Schema schema, Scope scope) {
    if (schema instanceof EnumSchema e) {
      return enumText(name, e);
    }
    if (isRecord(schema)) {
      return structText(name, schema, scope);
    }
    String type = goType(schema, name + "Item", scope);
    boolean composite = type.startsWith("[]") || type.startsWith("map[");
    return doc(name, schema.description()) + "type " + name + (composite ? " " : " = ") + type;
  }

  /**
   * Declares an inline type named from {@code hint}. {@code render} gets the claimed name and a
   * scope for the types nested in it; the declaration goes first, then the nested ones.
   */
  private String inline(String hint, Scope scope, BiFunction<String, Scope, String> render) {
    String name = claimName(hint, MODEL);
    Scope child = new Scope();
    String text = render.apply(name, child);
    scope.declarations.add(text);
    scope.declarations.addAll(child.declarations);
    scope.imports.addAll(child.imports);
    return name;
  }

  private String structText(String name, Schema schema, Scope scope) {
    Props props = propsOf(schema);
    Set<String> fields = new HashSet<>();
    List<String[]> rows = new ArrayList<>();
    for (var entry : props.properties().entrySet()) {
      String raw = entry.getKey();
      Schema property = entry.getValue();
      boolean required = props.required().contains(raw);
      String hint = name + go.type(raw);
      String type = fieldType(property, required, hint, scope);
      boolean omitEmpty = !(required && !nullable(property));
      if (!omitEmpty && recursiveRef(property)) {
        type = "*" + type;
      }
      rows.add(
          new String[] {
            claimNumbered(go.member(raw), fields),
            type,
            "`json:\"" + jsonTag(name, raw, omitEmpty) + "\"`"
          });
    }
    return doc(name, schema.description())
        + "type "
        + name
        + " struct {\n"
        + indented(align(rows))
        + "\n}";
  }

  private String enumText(String name, EnumSchema e) {
    String underlying =
        switch (e.type()) {
          case STRING -> "string";
          case INTEGER -> "int64";
          case NUMBER -> "float64";
          case BOOLEAN -> "bool";
        };
    String text = doc(name, e.description()) + "type " + name + " " + underlying;
    if (e.values().isEmpty()) {
      return text;
    }
    List<String[]> rows = new ArrayList<>();
    for (String raw : e.values()) {
      String constant = claimNumbered(name + go.type(raw), taken);
      rows.add(new String[] {constant, name + " = " + literal(e.type(), raw)});
    }
    return text + "\n\nconst (\n" + indented(align(rows)) + "\n)";
  }

  /** The Go literal of an enum value of {@code type}. */
  private static String literal(PrimitiveType type, String raw) {
    return switch (type) {
      case STRING -> GoClientView.goString(raw);
      case INTEGER -> Long.toString(Long.parseLong(raw));
      case NUMBER -> Double.toString(Double.parseDouble(raw));
      case BOOLEAN -> {
        if (!"true".equals(raw) && !"false".equals(raw)) {
          throw new IllegalArgumentException("boolean enum value is not true or false: " + raw);
        }
        yield raw;
      }
    };
  }

  /**
   * The JSON name in a struct tag. A property named {@code -} is written {@code -,} so that it is a
   * name rather than an ignored field; a name that a tag cannot hold is an error.
   */
  private static String jsonTag(String struct, String raw, boolean omitEmpty) {
    if (raw.isEmpty() || BAD_JSON_NAME.matcher(raw).find()) {
      throw new IllegalArgumentException(
          struct + "." + raw + " cannot be a JSON name in a Go struct tag");
    }
    String key = "-".equals(raw) ? "-," : raw;
    if (!omitEmpty) {
      return key;
    }
    return key + (key.endsWith(",") ? "" : ",") + "omitempty";
  }

  /**
   * Whether a required, non-nullable reference names a struct that reaches itself through value
   * fields. Such a field is a pointer, since Go cannot hold a value inside itself.
   */
  private boolean recursiveRef(Schema schema) {
    return schema instanceof RefSchema r
        && shape(schema) == Shape.STRUCT
        && reaches(r.name(), r.name(), new HashSet<>());
  }

  /** Whether the schema named {@code from} reaches {@code goal} through value fields. */
  private boolean reaches(String from, String goal, Set<String> seen) {
    Set<String> next = new LinkedHashSet<>();
    valueRefs(target(from), next);
    for (String name : next) {
      if (name.equals(goal) || (seen.add(name) && reaches(name, goal, seen))) {
        return true;
      }
    }
    return false;
  }

  /**
   * The named schemas that the value fields of {@code schema} hold: required, non-nullable ones.
   */
  private void valueRefs(Schema schema, Set<String> out) {
    Props props = propsOf(schema);
    for (var entry : props.properties().entrySet()) {
      if (props.required().contains(entry.getKey()) && !nullable(entry.getValue())) {
        collectRefs(entry.getValue(), out);
      }
    }
  }

  private void collectRefs(Schema schema, Set<String> out) {
    if (schema instanceof RefSchema r) {
      out.add(r.name());
    } else if (isRecord(schema)) {
      valueRefs(schema, out);
    }
  }

  /** The schemas a schema passes through to reach its type: references, and single-part allOf. */
  private List<Schema> chain(Schema schema) {
    List<Schema> out = new ArrayList<>(List.of(schema));
    Set<String> names = new HashSet<>();
    Schema current = schema;
    while (true) {
      if (current instanceof RefSchema r) {
        if (!names.add(r.name())) {
          throw new IllegalArgumentException("schema " + r.name() + " refers only to itself");
        }
        current = target(r.name());
      } else if (current instanceof AllOfSchema a && a.parts().size() == 1 && !isRecord(a)) {
        current = a.parts().get(0);
      } else {
        return out;
      }
      out.add(current);
    }
  }

  /** The properties of an object or allOf schema, with the parts of an allOf merged in. */
  private Props propsOf(Schema schema) {
    Map<String, Schema> properties = new LinkedHashMap<>();
    Set<String> required = new LinkedHashSet<>();
    collect(schema, properties, required);
    return new Props(properties, required);
  }

  private void collect(Schema schema, Map<String, Schema> properties, Set<String> required) {
    switch (schema) {
      case ObjectSchema o -> {
        properties.putAll(o.properties());
        required.addAll(o.required());
      }
      case AllOfSchema a -> a.parts().forEach(part -> collect(part, properties, required));
      case RefSchema r -> collect(target(r.name()), properties, required);
      default -> {}
    }
  }

  /** Whether a schema becomes a struct: an object or allOf with at least one property. */
  private boolean isRecord(Schema schema) {
    return (schema instanceof ObjectSchema || schema instanceof AllOfSchema)
        && !propsOf(schema).properties().isEmpty();
  }

  private Schema target(String name) {
    Schema schema = schemas.get(name);
    if (schema == null) {
      throw new IllegalArgumentException("no schema named " + name);
    }
    return schema;
  }

  private String typeName(String name) {
    String type = typeNames.get(name);
    if (type == null) {
      throw new IllegalArgumentException("no schema named " + name);
    }
    return type;
  }

  private String scalar(PrimitiveSchema p, Scope scope) {
    return switch (p.type()) {
      case STRING -> {
        if ("date-time".equals(p.format())) {
          scope.imports.add(TIME);
          yield "time.Time";
        }
        yield "string";
      }
      case INTEGER -> "int64";
      case NUMBER -> "float64";
      case BOOLEAN -> "bool";
    };
  }

  private static String raw(Scope scope) {
    scope.imports.add(ENCODING_JSON);
    return "json.RawMessage";
  }

  /** Pads every cell but the last of each row to the widest cell in its column, as gofmt does. */
  private static List<String> align(List<String[]> rows) {
    int columns = rows.stream().mapToInt(row -> row.length).max().orElse(0);
    int[] widths = new int[columns];
    for (String[] row : rows) {
      for (int i = 0; i < row.length - 1; i++) {
        widths[i] = Math.max(widths[i], width(row[i]));
      }
    }
    List<String> lines = new ArrayList<>();
    for (String[] row : rows) {
      StringBuilder line = new StringBuilder();
      for (int i = 0; i < row.length; i++) {
        line.append(row[i]);
        if (i < row.length - 1) {
          line.append(" ".repeat(widths[i] - width(row[i]) + 1));
        }
      }
      lines.add(line.toString());
    }
    return lines;
  }

  private static int width(String text) {
    return text.codePointCount(0, text.length());
  }

  /** The lines, each indented by one tab, joined by newlines. */
  private static String indented(List<String> lines) {
    return lines.stream().map(line -> "\t" + line).collect(Collectors.joining("\n"));
  }

  /** A doc comment for a declaration, or nothing when there is no description. */
  private static String doc(String name, String description) {
    String text = description == null ? "" : GoClientView.oneLine(description);
    return text.isEmpty() ? "" : "// " + name + ": " + text + "\n";
  }
}
