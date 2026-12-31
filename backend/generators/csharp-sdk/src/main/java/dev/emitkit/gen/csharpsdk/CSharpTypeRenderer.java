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
import dev.emitkit.spec.naming.Language;
import dev.emitkit.spec.naming.NameStrategy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * C# types for an API's schemas, and the files under {@code Models/} that declare them. A named
 * schema gets a file: an object or allOf with properties is a record, a string enum is a struct of
 * wire values, and an empty top-level object is an empty record. An inline object, allOf or string
 * enum gets a file named after its owner and property. Aliases (scalars, arrays, refs, maps,
 * numeric and boolean enums) get no file and are inlined where they are used. A oneOf is a {@code
 * JsonNode}.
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

  /** A record, or an empty record when it has no properties. Rendered by {@code model-record}. */
  record RecordView(
      String namespace,
      String name,
      boolean hasDescription,
      String description,
      boolean hasProperties,
      boolean usesJsonNode,
      boolean hasUsings,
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
  private final NameStrategy csharp = NameStrategy.forLanguage(Language.CSHARP);
  private final Set<String> taken = new HashSet<>();

  /** Top-level schema name to the C# type that declares it. Holds the named schemas only. */
  private final Map<String, String> namedTypes = new HashMap<>();

  /** Alias schemas being expanded, so that a self-referential alias stops. */
  private final Set<String> expanding = new HashSet<>();

  /** The model files by type name, so that they come out sorted. */
  private final Map<String, ModelFile> files = new TreeMap<>();

  /** Claims the names of the named schemas first, so that inline types never take them. */
  CSharpTypeRenderer(ApiModel model, String namespace, String clientName) {
    this.schemas = model.schemas();
    this.namespace = namespace;
    taken.add(clientName);
    for (Operation operation : model.operations()) {
      taken.add(csharp.type(operation.tag()) + "Api");
    }
    for (var entry : schemas.entrySet()) {
      if (isNamed(entry.getValue())) {
        String name = claim(csharp.type(entry.getKey()));
        namedTypes.put(entry.getKey(), name);
      }
    }
  }

  /**
   * The model files of the API, sorted by type name. Rendering claims the inline names, so call
   * this once.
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
    return switch (schema) {
      case PrimitiveSchema p -> scalar(p.type(), p.format());
      case EnumSchema e -> enumType(e, hint);
      case RefSchema r -> reference(r, hint);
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
    if (schema.nullable()) {
      return true;
    }
    return schema instanceof RefSchema r && seen.add(r.name()) && nullable(target(r.name()), seen);
  }

  private String element(Schema items, String hint) {
    return type(items, hint) + (nullable(items) ? "?" : "");
  }

  private String reference(RefSchema r, String hint) {
    String named = namedTypes.get(r.name());
    if (named != null) {
      return named;
    }
    if (!expanding.add(r.name())) {
      return "JsonNode";
    }
    try {
      return type(target(r.name()), hint);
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
      case STRING -> {
        String name = claim(hint);
        add(enumFile(name, e));
        yield name;
      }
      case INTEGER -> "long";
      case NUMBER -> "double";
      case BOOLEAN -> "bool";
    };
  }

  private String inlineRecord(String hint, Schema schema) {
    String name = claim(hint);
    add(recordFile(name, schema));
    return name;
  }

  /** Whether a top-level schema is declared as a type of its own. */
  private boolean isNamed(Schema schema) {
    return switch (schema) {
      case EnumSchema e -> e.type() == PrimitiveType.STRING;
      case ObjectSchema o -> isRecord(o) || o.additionalProperties() == null;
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
      String type = type(property, name + csharp.type(raw));
      Comment comment = comment(property.description());
      properties.add(
          new PropertyView(
              CSharpNames.literal(raw),
              unique(csharp.member(raw), reserved, used),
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
            namespace,
            name,
            comment.present(),
            comment.text(),
            !properties.isEmpty(),
            usesJsonNode,
            usesJsonNode || !properties.isEmpty(),
            properties));
  }

  private ModelFile enumFile(String name, EnumSchema e) {
    Set<String> reserved = new HashSet<>(ENUM_MEMBERS);
    reserved.add(name);
    Set<String> used = new HashSet<>();
    List<MemberView> members = new ArrayList<>();
    for (String raw : e.values()) {
      members.add(
          new MemberView(unique(csharp.type(raw), reserved, used), CSharpNames.literal(raw)));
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
