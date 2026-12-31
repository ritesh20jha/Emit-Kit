package dev.emitkit.gen.csharpsdk;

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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * C# types for an API's schemas, and the files under {@code Models/} that declare them. A named
 * schema gets a file: an object or allOf with properties is a record, and a string enum is a struct
 * of wire values. A top-level discriminated oneOf whose options are all records is an abstract
 * record that the options derive from, with a converter that picks the variant by its
 * discriminator. An inline object, allOf or string enum gets a file named after its owner and
 * property. Aliases (scalars, arrays, refs, maps, propertyless objects, numeric and boolean enums)
 * get no file and are inlined where they are used. Any other oneOf is a {@code JsonNode}.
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
      boolean hasBase,
      String base,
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

  /**
   * A polymorphic union, rendered by {@code model-union}. {@code discriminator} is the property
   * name as a C# literal, and {@code cases} the values that select each variant, in order.
   */
  record UnionView(
      String namespace,
      String name,
      String converter,
      boolean hasDescription,
      String description,
      String discriminator,
      List<CaseView> cases) {}

  /** One discriminator value, as a C# literal, and the C# type of the variant it selects. */
  record CaseView(String value, String type) {}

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

  /** A discriminator value and the variant it selects. */
  private record Case(String value, String variant) {}

  /** A polymorphic union: its discriminator property, its cases, and the variants it lists. */
  private record Union(String discriminator, List<Case> cases, List<String> variants) {}

  private final Map<String, Schema> schemas;
  private final String namespace;

  /**
   * Every type name in use, compared without case: names that differ only in case would collide as
   * file names on a case-insensitive file system.
   */
  private final Set<String> taken = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);

  /** Top-level schema name to the C# type that declares it. Holds the named schemas only. */
  private final Map<String, String> namedTypes = new HashMap<>();

  /** Top-level name of each polymorphic union, in document order. */
  private final Map<String, Union> unions = new LinkedHashMap<>();

  /** Variant schema name to the name of the polymorphic union it derives from. */
  private final Map<String, String> unionOf = new HashMap<>();

  /** Top-level name of each polymorphic union to the C# name of its converter. */
  private final Map<String, String> converterNames = new HashMap<>();

  /** Alias schema name to the C# type it expands to, computed once. */
  private final Map<String, String> aliasTypes = new HashMap<>();

  /** Alias schemas being expanded, so that a self-referential alias stops. */
  private final Set<String> expanding = new HashSet<>();

  /** Inline schema to the name it was given, so that a schema reached again keeps its name. */
  private final Map<Schema, String> inlineNames = new IdentityHashMap<>();

  /** The model files by type name, so that they come out sorted. */
  private final Map<String, ModelFile> files = new TreeMap<>();

  /**
   * Finds the polymorphic unions first, so that every variant knows its base before any file is
   * rendered. Then claims the names of the named schemas, so that inline types never take them, and
   * the converters' names after those.
   */
  CSharpTypeRenderer(ApiModel model, String namespace, String clientName) {
    this.schemas = model.schemas();
    this.namespace = namespace;
    taken.add(clientName);
    for (CSharpResourceRenderer.Group group : CSharpResourceRenderer.groups(model, clientName)) {
      taken.add(group.className());
    }
    for (var entry : schemas.entrySet()) {
      if (entry.getValue() instanceof OneOfSchema u) {
        polymorphic(u)
            .ifPresent(union -> {
              unions.put(entry.getKey(), union);
              for (String variant : union.variants()) {
                unionOf.put(variant, entry.getKey());
              }
            });
      }
    }
    for (var entry : schemas.entrySet()) {
      if (unions.containsKey(entry.getKey()) || isNamed(entry.getValue())) {
        namedTypes.put(entry.getKey(), claim(CSharpNames.typeName(entry.getKey())));
      }
    }
    for (String union : unions.keySet()) {
      converterNames.put(union, claim(namedTypes.get(union) + "Converter"));
    }
    // Each inline type is named by the schema that declares its property, in document order, so
    // that
    // an operation or a child schema that reaches a base's property first cannot rename it.
    for (var entry : schemas.entrySet()) {
      String owner = namedTypes.get(entry.getKey());
      if (owner != null) {
        nameOwnProperties(owner, entry.getValue());
      }
    }
  }

  /**
   * Renders the types of the properties that {@code schema} declares itself, named after {@code
   * owner}.
   */
  private void nameOwnProperties(String owner, Schema schema) {
    switch (schema) {
      case ObjectSchema o ->
          o.properties()
              .forEach((raw, property) -> type(property, owner + CSharpNames.typeName(raw)));
      case AllOfSchema a ->
          a.parts().stream()
              .filter(part -> !(part instanceof RefSchema))
              .forEach(part -> nameOwnProperties(owner, part));
      default -> {}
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
      Schema schema = entry.getValue();
      if (unions.containsKey(entry.getKey())) {
        add(unionFile(name, entry.getKey(), (OneOfSchema) schema));
      } else if (schema instanceof EnumSchema e) {
        add(enumFile(name, e));
      } else {
        String unionName = unionOf.get(entry.getKey());
        add(recordFile(name, schema, unionName == null ? null : namedTypes.get(unionName)));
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
      String type = type(target(r.name()), aliasHint(r.name()));
      aliasTypes.put(r.name(), type);
      return type;
    } finally {
      expanding.remove(r.name());
    }
  }

  /**
   * The name of an inline type that an alias holds: {@code {Alias}Item} for an array, {@code
   * {Alias}Value} for a map, else the alias's own name. Every reference to the alias then reuses
   * one type, so the name is the same everywhere.
   */
  private String aliasHint(String alias) {
    String name = CSharpNames.typeName(alias);
    return switch (unwrap(target(alias))) {
      case ArraySchema a -> name + "Item";
      case ObjectSchema o when o.additionalProperties() != null -> name + "Value";
      default -> name;
    };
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
    return declareInline(hint, schema, name -> recordFile(name, schema, null));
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

  /**
   * The polymorphic union that {@code u} makes, if it is one: a discriminator, at least one option,
   * every option (after {@link #unwrap}) a ref to a named record that has the discriminator
   * property, and no option already the variant of an earlier union. A repeated option counts once.
   */
  private Optional<Union> polymorphic(OneOfSchema u) {
    String discriminator = u.discriminator();
    if (discriminator == null || u.options().isEmpty()) {
      return Optional.empty();
    }
    Set<String> variants = new LinkedHashSet<>();
    for (Schema option : u.options()) {
      if (!(unwrap(option) instanceof RefSchema r)
          || !isVariant(r.name(), discriminator)
          || unionOf.containsKey(r.name())) {
        return Optional.empty();
      }
      variants.add(r.name());
    }
    List<Case> cases = new ArrayList<>();
    Set<String> values = new HashSet<>();
    for (String variant : variants) {
      for (String value : discriminatorValues(u, variant)) {
        if (values.add(value)) {
          cases.add(new Case(value, variant));
        }
      }
    }
    return Optional.of(new Union(discriminator, cases, List.copyOf(variants)));
  }

  /** Whether the top-level schema {@code name} is a record that has the discriminator property. */
  private boolean isVariant(String name, String discriminator) {
    Schema target = target(name);
    return (target instanceof ObjectSchema || target instanceof AllOfSchema)
        && isNamed(target)
        && propsOf(target).properties().containsKey(discriminator);
  }

  /**
   * The discriminator values that select {@code variant}: its mapping keys in document order, else
   * the one value of a one-value string enum, else its schema name.
   */
  private List<String> discriminatorValues(OneOfSchema u, String variant) {
    List<String> mapped =
        u.mapping().entrySet().stream()
            .filter(entry -> entry.getValue().equals(variant))
            .map(Map.Entry::getKey)
            .toList();
    if (!mapped.isEmpty()) {
      return mapped;
    }
    Schema property = propsOf(target(variant)).properties().get(u.discriminator());
    if (resolved(property) instanceof EnumSchema e
        && e.type() == PrimitiveType.STRING
        && e.values().size() == 1) {
      return e.values();
    }
    return List.of(variant);
  }

  /** {@code schema} with allOf wrappers removed and refs followed, at each step. */
  private Schema resolved(Schema schema) {
    Set<String> seen = new HashSet<>();
    Schema current = unwrap(schema);
    while (current instanceof RefSchema r && seen.add(r.name())) {
      current = unwrap(target(r.name()));
    }
    return current;
  }

  private boolean isRecord(Schema schema) {
    return (schema instanceof ObjectSchema || schema instanceof AllOfSchema)
        && !propsOf(schema).properties().isEmpty();
  }

  /** The file of a record, which derives from {@code base} when it is a union's variant. */
  private ModelFile recordFile(String name, Schema schema, String base) {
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
              CSharpNames.unique(CSharpNames.memberName(raw), reserved, used),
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
            base != null,
            base,
            comment.present(),
            comment.text(),
            usesJsonNode,
            properties));
  }

  private ModelFile unionFile(String name, String key, OneOfSchema oneOf) {
    List<CaseView> cases =
        unions.get(key).cases().stream()
            .map(c -> new CaseView(CSharpNames.literal(c.value()), namedTypes.get(c.variant())))
            .toList();
    Comment comment = comment(oneOf.description());
    return new ModelFile(
        name,
        "model-union.cs",
        new UnionView(
            namespace,
            name,
            converterNames.get(key),
            comment.present(),
            comment.text(),
            CSharpNames.literal(unions.get(key).discriminator()),
            cases));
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
              CSharpNames.unique(CSharpNames.typeName(raw), reserved, used),
              CSharpNames.literal(raw)));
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
