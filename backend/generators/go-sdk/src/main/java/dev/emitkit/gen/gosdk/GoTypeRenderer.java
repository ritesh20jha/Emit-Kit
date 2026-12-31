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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiFunction;
import java.util.stream.Collectors;

/**
 * Go types for an API's schemas, and the declarations of models.go. Every top-level schema is
 * declared under its Go name: a struct, a typed enum, a union wrapper, or an alias. An inline
 * object, enum or union is declared under a name built from its owner, right after the owner.
 * Services reuse {@link #goType}, {@link #fieldType} and {@link #claimName} for the types they
 * declare, so models.go must be rendered before they claim names.
 */
final class GoTypeRenderer {

  private static final String ENCODING_JSON = "encoding/json";
  private static final String FMT = "fmt";
  private static final String TIME = "time";
  private static final String MODEL = "Model";

  /** Punctuation that encoding/json accepts in a tag name, besides letters, digits and space. */
  private static final String JSON_PUNCTUATION = "!#$%&()*+-./:;<=>?@[]^_{|}~ ";

  /** What a schema resolves to, which decides its Go type and how a property holds it. */
  enum Shape {
    SCALAR,
    ENUM,
    ARRAY,
    MAP,
    /** A struct, or the wrapper of a discriminated union. */
    STRUCT,
    /** {@code json.RawMessage}: a free-form object or a oneOf that is not a wrapper. */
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

  /**
   * Every inline record declared so far, by identity, with its name. Each is declared once (M14).
   */
  private final Map<Schema, String> declared = new IdentityHashMap<>();

  /**
   * The inline records whose declarations are being written. A value that reaches one is a pointer.
   */
  private final Set<Schema> declaring = identitySet();

  /** The named schemas that each named schema holds by value, computed once (M8). */
  private final Map<String, Set<String>> valueRefsByName = new HashMap<>();

  /** Whether each named schema reaches itself through value fields, computed once (M8). */
  private final Map<String, Boolean> recursiveByName = new HashMap<>();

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
      String known = declared.get(schema);
      if (known != null) {
        return known;
      }
      return inline(hint, scope, (name, child) -> recordText(name, schema, child));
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
      case OneOfSchema u ->
          isWrapper(u)
              ? inline(hint, scope, (name, child) -> unionText(name, u, child))
              : raw(scope);
    };
  }

  /**
   * The Go type of a struct field or optional parameter: a pointer, unless the schema is required
   * and not nullable, or already nilable (an array, a map or raw JSON). {@code breakCycle} forces a
   * pointer where a value would make a type contain itself.
   */
  String fieldType(Schema schema, boolean required, String hint, Scope scope, boolean breakCycle) {
    String type = goType(schema, hint, scope);
    boolean value = !breakCycle && ((required && !nullable(schema)) || nilable(schema));
    return value ? type : "*" + type;
  }

  /**
   * The schema that {@code schema} resolves to through references and single-part allOf wrappers.
   */
  Schema resolve(Schema schema) {
    return chain(schema).getLast();
  }

  /** How a schema resolves through references and single-part allOf wrappers. */
  Shape shape(Schema schema) {
    Schema resolved = resolve(schema);
    return switch (resolved) {
      case PrimitiveSchema p -> Shape.SCALAR;
      case EnumSchema e -> Shape.ENUM;
      case ArraySchema a -> Shape.ARRAY;
      case ObjectSchema o ->
          isRecord(o) ? Shape.STRUCT : o.additionalProperties() == null ? Shape.RAW : Shape.MAP;
      case AllOfSchema a -> isRecord(a) ? Shape.STRUCT : Shape.RAW;
      case OneOfSchema u -> isWrapper(u) ? Shape.STRUCT : Shape.RAW;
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
   * The struct of an inline record, declared under {@code name}. The record keeps that name for the
   * rest of the package, so meeting it again yields the same name. While it is being written it is
   * in {@link #declaring}, so a value that reaches it is a pointer.
   */
  private String recordText(String name, Schema schema, Scope scope) {
    declared.put(schema, name);
    declaring.add(schema);
    String text = structText(name, schema, scope);
    declaring.remove(schema);
    return text;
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
    if (schema instanceof OneOfSchema u && isWrapper(u)) {
      return unionText(name, u, scope);
    }
    chain(schema); // throws on a reference cycle, which would alias a name to itself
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
      boolean required = props.required().contains(raw);
      String type =
          fieldType(
              entry.getValue(),
              required,
              name + go.type(raw),
              scope,
              mustBePointer(entry.getValue()));
      rows.add(
          new String[] {
            claimNumbered(go.member(raw), fields),
            type,
            "`json:\"" + jsonTag(name, raw, !required) + "\"`"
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

  /**
   * A discriminated union: a struct with one pointer per option, and the two JSON methods. The
   * methods read the discriminator and decode the option it names; marshalling writes the one
   * option that is set.
   */
  private String unionText(String name, OneOfSchema union, Scope scope) {
    scope.imports.add(ENCODING_JSON);
    scope.imports.add(FMT);
    List<String> refs =
        union.options().stream().map(option -> ((RefSchema) option).name()).distinct().toList();
    Set<String> claimed = new HashSet<>();
    refs.forEach(ref -> claimed.addAll(mappedValues(union, ref)));
    List<Branch> branches = new ArrayList<>();
    List<String[]> rows = new ArrayList<>();
    for (String ref : refs) {
      List<String> mapped = mappedValues(union, ref);
      List<String> values = mapped.isEmpty() ? fallbackValues(union, ref, claimed) : mapped;
      String type = typeName(ref);
      branches.add(new Branch(type, values));
      rows.add(new String[] {type, "*" + type});
    }
    String struct =
        doc(name, union.description())
            + "type "
            + name
            + " struct {\n"
            + indented(align(rows))
            + "\n}";
    String tag = "`json:\"" + jsonTag(name, union.discriminator(), false) + "\"`";
    return struct + "\n\n" + unionMethods(name, tag, branches);
  }

  /**
   * One option of a union, its field named by its Go type, and the discriminator values it takes.
   */
  private record Branch(String type, List<String> values) {}

  /** The discriminator values that name an option, in mapping order. */
  private static List<String> mappedValues(OneOfSchema union, String ref) {
    return union.mapping().entrySet().stream()
        .filter(entry -> entry.getValue().equals(ref))
        .map(Map.Entry::getKey)
        .toList();
  }

  /**
   * The values an option takes when it has no mapping: the single value its discriminator property
   * allows, else its schema name, as Java does. The property is resolved through its references. A
   * value already in {@code claimed} is left out, so that a case value appears once; the mapped
   * values claimed first.
   */
  private List<String> fallbackValues(OneOfSchema union, String ref, Set<String> claimed) {
    Schema property = propsOf(target(ref)).properties().get(union.discriminator());
    Schema resolved = property == null ? null : resolve(property);
    String value =
        resolved instanceof EnumSchema e && e.values().size() == 1 ? e.values().get(0) : ref;
    return claimed.add(value) ? List.of(value) : List.of();
  }

  /**
   * The UnmarshalJSON and MarshalJSON methods of a wrapper. {@code tag} is the discriminator's
   * struct tag. {@code branches} gives each option its Go type and the discriminator values that
   * select it; they become the switch cases and the checks that count the options set.
   */
  private static String unionMethods(String name, String tag, List<Branch> branches) {
    String cases =
        branches.stream()
            .flatMap(branch ->
                branch.values().stream()
                    .map(value ->
                        ("\tcase %1$s:\n"
                                + "\t\tv.%2$s = new(%2$s)\n"
                                + "\t\treturn json.Unmarshal(data, v.%2$s)\n")
                            .formatted(GoClientView.goString(value), branch.type())))
            .collect(Collectors.joining());
    String sets =
        branches.stream()
            .map(branch ->
                "\tif v.%1$s != nil {\n\t\tvalue = v.%1$s\n\t\tset++\n\t}\n"
                    .formatted(branch.type()))
            .collect(Collectors.joining());
    return ("func (v *%1$s) UnmarshalJSON(data []byte) error {\n"
            + "\tif string(data) == \"null\" {\n"
            + "\t\treturn nil\n"
            + "\t}\n"
            + "\t*v = %1$s{}\n"
            + "\tvar probe struct {\n"
            + "\t\tD string %2$s\n"
            + "\t}\n"
            + "\tif err := json.Unmarshal(data, &probe); err != nil {\n"
            + "\t\treturn err\n"
            + "\t}\n"
            + "\tswitch probe.D {\n"
            + "%3$s"
            + "\t}\n"
            + "\treturn fmt.Errorf(\"unknown %1$s type %%q\", probe.D)\n"
            + "}\n"
            + "\n"
            + "func (v %1$s) MarshalJSON() ([]byte, error) {\n"
            + "\tvar value any\n"
            + "\tset := 0\n"
            + "%4$s"
            + "\tif set != 1 {\n"
            + "\t\treturn nil, fmt.Errorf(\"%1$s has %%d options set, want exactly one\", set)\n"
            + "\t}\n"
            + "\treturn json.Marshal(value)\n"
            + "}")
        .formatted(name, tag, cases, sets);
  }

  /** The Go literal of an enum value of {@code type}. */
  private static String literal(PrimitiveType type, String raw) {
    return switch (type) {
      case STRING -> GoClientView.goString(raw);
      case INTEGER -> Long.toString(Long.parseLong(raw));
      case NUMBER -> Double.toString(Double.parseDouble(raw)).replace('E', 'e');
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
    if (!validJsonName(raw)) {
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
   * Whether a field must be a pointer so that its type does not contain itself: an inline schema
   * that is being declared (M14), or a reference to a struct that reaches itself through value
   * fields (M8).
   */
  private boolean mustBePointer(Schema schema) {
    return declaring.contains(unwrapSingle(schema)) || recursiveRef(schema);
  }

  private boolean recursiveRef(Schema schema) {
    Schema unwrapped = unwrapSingle(schema);
    return unwrapped instanceof RefSchema r
        && shape(unwrapped) == Shape.STRUCT
        && recursive(r.name());
  }

  /** The schema under the allOf wrappers that have exactly one part, which are that part (M13). */
  private static Schema unwrapSingle(Schema schema) {
    Schema current = schema;
    while (current instanceof AllOfSchema a && a.parts().size() == 1) {
      current = a.parts().get(0);
    }
    return current;
  }

  /** Whether the named schema reaches itself through value fields. Each name is answered once. */
  private boolean recursive(String name) {
    Boolean known = recursiveByName.get(name);
    if (known == null) {
      known = reachesItself(name);
      recursiveByName.put(name, known);
    }
    return known;
  }

  /** Walks the value references from {@code start} until {@code start} is met again. */
  private boolean reachesItself(String start) {
    Set<String> seen = new HashSet<>();
    Deque<String> pending = new ArrayDeque<>(valueRefsOf(start));
    while (!pending.isEmpty()) {
      String name = pending.pop();
      if (name.equals(start)) {
        return true;
      }
      if (seen.add(name)) {
        pending.addAll(valueRefsOf(name));
      }
    }
    return false;
  }

  /** The named schemas that the value fields of the named schema hold. Computed once per name. */
  private Set<String> valueRefsOf(String name) {
    Set<String> refs = valueRefsByName.get(name);
    if (refs == null) {
      refs = new LinkedHashSet<>();
      valueRefs(target(name), refs, identitySet());
      valueRefsByName.put(name, refs);
    }
    return refs;
  }

  /**
   * The named schemas that the value fields of {@code schema} hold: required, non-nullable ones.
   * {@code visiting} holds the inline schemas already walked, so a schema that merges itself ends.
   */
  private void valueRefs(Schema schema, Set<String> out, Set<Schema> visiting) {
    if (!visiting.add(schema)) {
      return;
    }
    Props props = propsOf(schema);
    for (var entry : props.properties().entrySet()) {
      if (props.required().contains(entry.getKey()) && !nullable(entry.getValue())) {
        collectRefs(entry.getValue(), out, visiting);
      }
    }
  }

  private void collectRefs(Schema schema, Set<String> out, Set<Schema> visiting) {
    Schema unwrapped = unwrapSingle(schema);
    if (unwrapped instanceof RefSchema r) {
      out.add(r.name());
    } else if (isRecord(unwrapped)) {
      valueRefs(unwrapped, out, visiting);
    }
  }

  private static Set<Schema> identitySet() {
    return Collections.newSetFromMap(new IdentityHashMap<>());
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
      } else if (current instanceof AllOfSchema a && a.parts().size() == 1) {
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
    collect(schema, properties, required, new HashSet<>());
    return new Props(properties, required);
  }

  /**
   * Adds the properties of a schema and of its allOf parts. A reference is merged once, so a schema
   * that merges itself ends.
   */
  private void collect(
      Schema schema, Map<String, Schema> properties, Set<String> required, Set<String> merged) {
    switch (schema) {
      case ObjectSchema o -> {
        properties.putAll(o.properties());
        required.addAll(o.required());
      }
      case AllOfSchema a -> a.parts().forEach(part -> collect(part, properties, required, merged));
      case RefSchema r -> {
        if (merged.add(r.name())) {
          collect(target(r.name()), properties, required, merged);
        }
      }
      default -> {}
    }
  }

  /**
   * Whether a schema becomes a struct: an object, or an allOf with other than one part, with at
   * least one property.
   */
  private boolean isRecord(Schema schema) {
    boolean structural =
        schema instanceof ObjectSchema
            || (schema instanceof AllOfSchema a && a.parts().size() != 1);
    return structural && !propsOf(schema).properties().isEmpty();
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

  /**
   * Whether a oneOf is a wrapper: it has a discriminator, and every option is a reference to a
   * struct. Any other oneOf is raw JSON.
   */
  private boolean isWrapper(OneOfSchema union) {
    return union.discriminator() != null
        && !union.options().isEmpty()
        && union.options().stream()
            .allMatch(option -> option instanceof RefSchema r && isRecord(chain(r).getLast()));
  }

  private static String raw(Scope scope) {
    scope.imports.add(ENCODING_JSON);
    return "json.RawMessage";
  }

  /** Pads every cell but the last of each row to the widest cell in its column, as gofmt does. */
  static List<String> align(List<String[]> rows) {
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

  static int width(String text) {
    return text.codePointCount(0, text.length());
  }

  /** The lines, each indented by one tab, joined by newlines. */
  static String indented(List<String> lines) {
    return lines.stream().map(line -> "\t" + line).collect(Collectors.joining("\n"));
  }

  /** A doc comment for a declaration, or nothing when there is no description. */
  private static String doc(String name, String description) {
    String text = description == null ? "" : commentText(description);
    return text.isEmpty() ? "" : "// " + name + ": " + text + "\n";
  }

  /**
   * {@code description} as comment text: one line, with each run of quotes or backticks cut to one,
   * since gofmt rewrites a doubled one into a curly quote. Method comments use it too.
   */
  static String commentText(String description) {
    return GoClientView.oneLine(description).replaceAll("(['`])\\1+", "$1");
  }

  /** Whether encoding/json keeps the name in a tag: letters, digits, space and some punctuation. */
  private static boolean validJsonName(String name) {
    return !name.isEmpty()
        && name.codePoints()
            .allMatch(c ->
                Character.isLetter(c) || Character.isDigit(c) || JSON_PUNCTUATION.indexOf(c) >= 0);
  }
}
