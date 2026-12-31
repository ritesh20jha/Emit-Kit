package dev.emitkit.gen.csharpsdk;

import dev.emitkit.spec.model.AllOfSchema;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.ArraySchema;
import dev.emitkit.spec.model.EnumSchema;
import dev.emitkit.spec.model.ObjectSchema;
import dev.emitkit.spec.model.OneOfSchema;
import dev.emitkit.spec.model.Operation;
import dev.emitkit.spec.model.PrimitiveSchema;
import dev.emitkit.spec.model.PrimitiveType;
import dev.emitkit.spec.model.RefSchema;
import dev.emitkit.spec.model.Schema;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * C# types for an API's schemas, and the files under {@code Models/} that declare them. A named
 * schema gets a file: an object or allOf with properties is a record, and a string enum is a struct
 * of wire values. An inline object, allOf or string enum gets a file named after its owner and
 * property. Aliases (scalars, arrays, refs, maps, propertyless objects, numeric and boolean enums)
 * get no file and are inlined where they are used. A oneOf is a {@code JsonNode}.
 */
final class CSharpTypeRenderer {

  /** Member names a record declares or inherits; a property with one gets {@code _}. */
  private static final Set<String> RECORD_MEMBERS =
      Set.of(
          "Clone",
          "EqualityContract",
          "Equals",
          "Finalize",
          "GetHashCode",
          "GetType",
          "MemberwiseClone",
          "PrintMembers",
          "ReferenceEquals",
          "ToString");

  /** Member names a generated enum declares or inherits; a value with one gets {@code _}. */
  private static final Set<String> ENUM_MEMBERS =
      Set.of(
          "Converter",
          "Deconstruct",
          "Equals",
          "Finalize",
          "GetHashCode",
          "GetType",
          "MemberwiseClone",
          "PrintMembers",
          "ReferenceEquals",
          "ToString",
          "Value");

  private static final Pattern JSON_NODE = Pattern.compile("\\bJsonNode\\b");

  /**
   * A file under {@code Models/}: the type it declares, and the template and view that render it.
   */
  record ModelFile(String typeName, String template, Object view) {}

  /** A record. Rendered by {@code model-record}. */
  record RecordView(
      String namespace,
      String name,
      boolean hasDescription,
      String description,
      boolean usesJsonNode,
      List<PropertyView> properties) {}

  /**
   * A record property. {@code type} carries its {@code ?} when the property is optional or
   * nullable. {@code required} is the C# keyword; {@code neverIgnored} marks a required property
   * that may be null, which the transport would otherwise drop.
   */
  record PropertyView(
      String jsonName,
      String name,
      String type,
      boolean required,
      boolean neverIgnored,
      boolean hasDescription,
      String description) {}

  /** A string enum, rendered by {@code model-enum}. */
  record EnumView(
      String namespace,
      String name,
      boolean hasDescription,
      String description,
      List<MemberView> members) {}

  /** A wire value: its C# member name and the value as a C# string literal. */
  record MemberView(String member, String value) {}

  /** Properties of an object or allOf schema, with the parts of an allOf merged in. */
  private record Props(Map<String, Schema> properties, Set<String> required) {}

  private final Map<String, Schema> schemas;
  private final String namespace;
  private final Set<String> taken = new HashSet<>();

  /** Top-level schema name to the C# type that declares it. Holds the named schemas only. */
  private final Map<String, String> namedTypes = new HashMap<>();

  /** Alias schema name to the C# type it expands to, computed once. */
  private final Map<String, String> aliasTypes = new HashMap<>();

  /** Alias schemas being expanded, so that a self-referential alias stops. */
  private final Set<String> expanding = new HashSet<>();

  /** Inline schema to the name it was given, so that a schema reached again keeps its name. */
  private final Map<Schema, String> inlineNames = new IdentityHashMap<>();

  /** The model files by type name, so that they come out sorted. */
  private final Map<String, ModelFile> files = new TreeMap<>();

  /** Claims the names of the named schemas first, so that inline types never take them. */
  CSharpTypeRenderer(ApiModel model, String namespace, String clientName) {
    this.schemas = model.schemas();
    this.namespace = namespace;
    taken.add(clientName);
    for (Operation operation : model.operations()) {
      taken.add(CSharpNames.typeName(operation.tag()) + "Api");
    }
    for (var entry : schemas.entrySet()) {
      if (isNamed(entry.getValue())) {
        namedTypes.put(entry.getKey(), claim(CSharpNames.typeName(entry.getKey())));
      }
    }
  }

  /**
   * The model files of the API, sorted by type name. Rendering the named schemas claims the inline
   * names, so call this after every {@link #type} call: a file added later is not returned.
   */
  List<ModelFile> files() {
    for (var entry : schemas.entrySet()) {
      String name = namedTypes.get(entry.getKey());
      if (name == null) {
        continue;
      }
      if (entry.getValue() instanceof EnumSchema e) {
        add(enumFile(name, e));
      } else {
        add(recordFile(name, entry.getValue()));
      }
    }
    return List.copyOf(files.values());
  }

  /**
   * The C# type of {@code schema} without its {@code ?}, which {@link #nullable} decides. {@code
   * hint} names an inline object or enum, and the file it gets when it has one.
   */
  String type(Schema schema, String hint) {
    return switch (unwrap(schema)) {
      case PrimitiveSchema p -> scalar(p.type(), p.format());
      case EnumSchema e -> enumType(e, hint);
      case RefSchema r -> reference(r);
      case ArraySchema a -> "List<" + element(a.items(), hint) + ">";
      case ObjectSchema o -> objectType(o, hint);
      case AllOfSchema a -> isRecord(a) ? inlineRecord(hint, a) : "JsonNode";
      case OneOfSchema u -> "JsonNode";
    };
  }

  /**
   * Whether a value of {@code schema} may be null: it is nullable, or a ref to a nullable schema.
   */
  boolean nullable(Schema schema) {
    return nullable(schema, new HashSet<>());
  }

  private boolean nullable(Schema schema, Set<String> seen) {
    Schema unwrapped = unwrap(schema);
    if (unwrapped.nullable()) {
      return true;
    }
    return unwrapped instanceof RefSchema r
        && seen.add(r.name())
        && nullable(target(r.name()), seen);
  }

  /**
   * {@code schema} with an allOf that only wraps one ref replaced by that ref, so that a
   * description on the allOf does not make a copy of the ref's type. The other parts must add no
   * properties, required names or additionalProperties.
   */
  private static Schema unwrap(Schema schema) {
    if (!(schema instanceof AllOfSchema all)) {
      return schema;
    }
    RefSchema only = null;
    for (Schema part : all.parts()) {
      if (part instanceof RefSchema r && only == null) {
        only = r;
      } else if (!(part instanceof ObjectSchema o) || addsMembers(o)) {
        return schema;
      }
    }
    if (only == null) {
      return schema;
    }
    return new RefSchema(only.name(), all.nullable() || only.nullable(), only.description());
  }

  private static boolean addsMembers(ObjectSchema o) {
    return !o.properties().isEmpty() || !o.required().isEmpty() || o.additionalProperties() != null;
  }

  private String element(Schema items, String hint) {
    return type(items, hint) + (nullable(items) ? "?" : "");
  }

  private String reference(RefSchema r) {
    String named = namedTypes.get(r.name());
    if (named != null) {
      return named;
    }
    String alias = aliasTypes.get(r.name());
    if (alias != null) {
      return alias;
    }
    if (!expanding.add(r.name())) {
      return "JsonNode";
    }
    try {
      // The alias's own type name is the hint, so that an inline type it holds has one name.
      String type = type(target(r.name()), CSharpNames.typeName(r.name()));
      aliasTypes.put(r.name(), type);
      return type;
    } finally {
      expanding.remove(r.name());
    }
  }

  private String objectType(ObjectSchema o, String hint) {
    if (isRecord(o)) {
      return inlineRecord(hint, o);
    }
    if (o.additionalProperties() != null) {
      return "Dictionary<string, " + element(o.additionalProperties(), hint) + ">";
    }
    return "JsonNode";
  }

  private String enumType(EnumSchema e, String hint) {
    return switch (e.type()) {
      case STRING -> declareInline(hint, e, name -> enumFile(name, e));
      case INTEGER -> "long";
      case NUMBER -> "double";
      case BOOLEAN -> "bool";
    };
  }

  private String inlineRecord(String hint, Schema schema) {
    return declareInline(hint, schema, name -> recordFile(name, schema));
  }

  /**
   * The name of an inline type: claimed and rendered the first time, and the same name every time
   * after, including when rendering it reaches it again.
   */
  private String declareInline(String hint, Schema schema, Function<String, ModelFile> render) {
    String known = inlineNames.get(schema);
    if (known != null) {
      return known;
    }
    String name = claim(hint);
    inlineNames.put(schema, name);
    add(render.apply(name));
    return name;
  }

  /** Whether a top-level schema is declared as a type of its own. */
  private boolean isNamed(Schema schema) {
    return switch (unwrap(schema)) {
      case EnumSchema e -> e.type() == PrimitiveType.STRING;
      case ObjectSchema o -> isRecord(o);
      case AllOfSchema a -> isRecord(a);
      default -> false;
    };
  }

  private boolean isRecord(Schema schema) {
    return (schema instanceof ObjectSchema || schema instanceof AllOfSchema)
        && !propsOf(schema).properties().isEmpty();
  }

  private ModelFile recordFile(String name, Schema schema) {
    Props props = propsOf(schema);
    Set<String> reserved = new HashSet<>(RECORD_MEMBERS);
    reserved.add(name);
    Set<String> used = new HashSet<>();
    List<PropertyView> properties = new ArrayList<>();
    for (var entry : props.properties().entrySet()) {
      String raw = entry.getKey();
      Schema property = entry.getValue();
      boolean required = props.required().contains(raw);
      boolean nullable = nullable(property);
      String type = type(property, name + CSharpNames.typeName(raw));
      Comment comment = comment(property.description());
      properties.add(
          new PropertyView(
              CSharpNames.literal(raw),
              unique(CSharpNames.memberName(raw), reserved, used),
              type + (required && !nullable ? "" : "?"),
              required && !nullable,
              required && nullable,
              comment.present(),
              comment.text()));
    }
    Comment comment = comment(schema.description());
    boolean usesJsonNode = properties.stream().anyMatch(p -> JSON_NODE.matcher(p.type()).find());
    return new ModelFile(
        name,
        "model-record.cs",
        new RecordView(
            namespace, name, comment.present(), comment.text(), usesJsonNode, properties));
  }

  private ModelFile enumFile(String name, EnumSchema e) {
    Set<String> reserved = new HashSet<>(ENUM_MEMBERS);
    reserved.add(name);
    Set<String> used = new HashSet<>();
    List<MemberView> members = new ArrayList<>();
    for (String raw : e.values()) {
      // A value's member is named as a type is, as the brief has it.
      members.add(
          new MemberView(
              unique(CSharpNames.typeName(raw), reserved, used), CSharpNames.literal(raw)));
    }
    Comment comment = comment(e.description());
    return new ModelFile(
        name,
        "model-enum.cs",
        new EnumView(namespace, name, comment.present(), comment.text(), members));
  }

  /** Properties of an object or allOf schema, with the parts of an allOf merged in. */
  private Props propsOf(Schema schema) {
    Map<String, Schema> properties = new LinkedHashMap<>();
    Set<String> required = new LinkedHashSet<>();
    collect(schema, properties, required, new HashSet<>());
    return new Props(properties, required);
  }

  /**
   * Merges the members of {@code schema} into the maps; {@code seen} holds the refs merged already.
   */
  private void collect(
      Schema schema, Map<String, Schema> properties, Set<String> required, Set<String> seen) {
    switch (schema) {
      case ObjectSchema o -> {
        properties.putAll(o.properties());
        required.addAll(o.required());
      }
      case AllOfSchema a -> a.parts().forEach(part -> collect(part, properties, required, seen));
      case RefSchema r -> {
        if (seen.add(r.name())) {
          collect(target(r.name()), properties, required, seen);
        }
      }
      default -> {}
    }
  }

  private Schema target(String name) {
    Schema schema = schemas.get(name);
    if (schema == null) {
      throw new IllegalArgumentException("no schema named " + name);
    }
    return schema;
  }

  /** The C# type name for {@code hint}, made unique and claimed. */
  private String claim(String hint) {
    String name = CSharpNames.safeTypeName(hint, taken);
    taken.add(name);
    return name;
  }

  private void add(ModelFile file) {
    files.put(file.typeName(), file);
  }

  /** {@code base} with {@code _} appended until it is neither reserved nor already used. */
  private static String unique(String base, Set<String> reserved, Set<String> used) {
    String name = base;
    while (reserved.contains(name) || used.contains(name)) {
      name += "_";
    }
    used.add(name);
    return name;
  }

  /** The C# type of a scalar. */
  static String scalar(PrimitiveType type, String format) {
    return switch (type) {
      case STRING ->
          "date-time".equals(format)
              ? "DateTimeOffset"
              : "date".equals(format) ? "DateOnly" : "string";
      case INTEGER -> "int32".equals(format) ? "int" : "long";
      case NUMBER -> "double";
      case BOOLEAN -> "bool";
    };
  }

  /** A description on one line, and whether there is one. */
  private record Comment(boolean present, String text) {}

  private static Comment comment(String description) {
    String text = description == null ? "" : CSharpNames.oneLine(description);
    return new Comment(!text.isEmpty(), text);
  }
}
