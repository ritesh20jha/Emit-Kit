package dev.emitkit.gen.kotlinsdk;

import dev.emitkit.gen.core.Templates;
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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Kotlin types for an API's schemas, and the files under {@code model/} that declare them. Every
 * top-level schema gets a file: an object or allOf with properties becomes a data class, a string
 * enum an enum class, a sealed union a sealed interface, and anything else a typealias. An inline
 * object with properties or an inline string enum gets a file too, named after its owner and
 * property. A caller asks for each type it needs with {@link #type}, then calls {@link #files}
 * once.
 */
final class KotlinTypeRenderer {

  static final String JSON_ELEMENT = "kotlinx.serialization.json.JsonElement";
  static final String SERIALIZABLE = "kotlinx.serialization.Serializable";
  static final String SERIAL_NAME = "kotlinx.serialization.SerialName";
  static final String EXPERIMENTAL = "kotlinx.serialization.ExperimentalSerializationApi";
  static final String JSON_CLASS_DISCRIMINATOR =
      "kotlinx.serialization.json.JsonClassDiscriminator";

  /**
   * The serialization plugin gives each enum class a companion object, so no entry may take this
   * name.
   */
  private static final String COMPANION = "Companion";

  /** A model file: its simple name and its full text. */
  record ModelFile(String name, String content) {}

  /**
   * A type at one use: its Kotlin name without the {@code ?}, and whether the use is nullable, so
   * that a caller can make a required value non-null or an optional one nullable.
   */
  record Typed(String name, boolean nullable) {
    /** The type as a declaration takes it, with {@code ?} when it is nullable. */
    String text() {
      return nullable ? name + "?" : name;
    }
  }

  /** A type to render: its raw schema name, or null when inline, its Kotlin name and schema. */
  private record Pending(String raw, String name, Schema schema) {}

  /** Where a type's text lands: the imports its file needs, and the alias being defined, if any. */
  private record Use(Set<String> imports, String alias) {}

  /** The view of a {@code model.kt} data class or typealias. */
  record ModelView(String packageName, List<String> imports, DataClass dataClass, Alias alias) {
    boolean hasImports() {
      return !imports.isEmpty();
    }
  }

  /**
   * The view of a class. It is a data class, or a plain class when no property is left. {@code
   * serialName} is null unless the class is an option of a sealed union, and {@code supertypes}
   * lists the sealed interfaces it implements, in order, empty when it implements none.
   */
  record DataClass(
      String name, String serialName, List<Property> properties, List<Supertype> supertypes) {
    boolean hasSerialName() {
      return serialName != null;
    }

    boolean hasProperties() {
      return !properties.isEmpty();
    }

    boolean multipleSupertypes() {
      return supertypes.size() > 1;
    }
  }

  /**
   * A sealed interface that a class implements: its Kotlin name, and whether it is first or last.
   */
  record Supertype(String name, boolean first, boolean last) {}

  /** The view of a {@code model-union.kt} sealed interface. */
  record UnionView(String packageName, List<String> imports, String name, String discriminator) {}

  /** A data class property. {@code optional} properties are nullable and default to null. */
  record Property(
      boolean hasSerialName, String serialName, String name, String type, boolean optional) {}

  record Alias(String name, String target) {}

  /** The view of a {@code model-enum.kt} enum class. */
  record EnumView(String packageName, List<String> imports, String name, List<EnumEntry> entries) {}

  /**
   * An enum entry: its wire value and its Kotlin name, both as Kotlin source. {@code last} entries
   * are not followed by a blank line.
   */
  record EnumEntry(String literal, String member, boolean last) {}

  private final KotlinSchemas schemas;
  private final String modelPackage;
  private final Templates templates;
  private final KotlinUnions unions;
  private final Map<String, String> topNames = new LinkedHashMap<>();

  /**
   * Every type name claimed so far. Names that differ only in case share a file on some systems.
   */
  private final Set<String> taken = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);

  private final List<Pending> pending = new ArrayList<>();
  private final List<ModelFile> files = new ArrayList<>();

  /** The name of each inline schema that contains itself, so that it is named once. */
  private final Map<Schema, String> recursiveNames = new HashMap<>();

  /** The most inline types one run may name, so that a runaway expansion fails fast. */
  private static final int MAX_INLINE_TYPES = 10_000;

  private int next;
  private int inlineTypes;

  /**
   * Names every top-level schema before any inline type is named. {@code taken} starts with the
   * client name and the name of each resource class, so that no model takes one of them.
   */
  KotlinTypeRenderer(ApiModel model, String packageName, String clientName, Templates templates) {
    this.schemas = new KotlinSchemas(model.schemas());
    this.unions = new KotlinUnions(schemas, model.operations());
    this.modelPackage = packageName + ".model";
    this.templates = templates;
    taken.add(clientName);
    for (Operation operation : model.operations()) {
      taken.add(KotlinResourceRenderer.className(operation.tag()));
    }
    // A file with only a typealias gets a file class named after it, so that name is taken.
    for (var entry : model.schemas().entrySet()) {
      if (rendersAsAlias(entry.getKey(), entry.getValue())) {
        taken.add(KotlinNames.typeName(entry.getKey()) + "Kt");
      }
    }
    for (var entry : model.schemas().entrySet()) {
      String name = claim(KotlinNames.typeName(entry.getKey()));
      topNames.put(entry.getKey(), name);
      pending.add(new Pending(entry.getKey(), name, entry.getValue()));
    }
  }

  /**
   * The Kotlin type of {@code schema} at one use, with {@code ?} when it is nullable. The fully
   * qualified names it needs, the models under the model package and {@code JsonElement}, are added
   * to {@code imports}, the set of the file that uses it. An inline object with properties or an
   * inline string enum is named {@code hint}, made unique, and gets a file from {@link #files}.
   * Each call on an inline schema makes a new type, so call it once per use.
   */
  String type(Schema schema, String hint, Set<String> imports) {
    return typed(schema, hint, imports).text();
  }

  /** {@link #type} as its name and nullability, so that a caller can change the nullability. */
  Typed typed(Schema schema, String hint, Set<String> imports) {
    return new Typed(typeBody(schema, hint, new Use(imports, null)), nullable(schema));
  }

  /** The membership of the option class {@code cls} in the sealed unions that list it, if any. */
  Optional<KotlinUnions.Membership> membershipOf(String cls) {
    return unions.membershipOf(cls);
  }

  /**
   * Whether {@link #render} makes a file with only a typealias for the schema: one that is neither
   * an enum, a data class nor a sealed interface.
   */
  private boolean rendersAsAlias(String raw, Schema schema) {
    if (KotlinSchemas.unwrap(schema) instanceof EnumSchema e && e.type() == PrimitiveType.STRING) {
      return false;
    }
    return !schemas.isRecord(schema) && !unions.isSealed(raw);
  }

  /**
   * The model files, one per type: every top-level schema, then each inline type in naming order.
   */
  List<ModelFile> files() {
    while (next < pending.size()) {
      files.add(render(pending.get(next++)));
    }
    return List.copyOf(files);
  }

  private ModelFile render(Pending p) {
    if (KotlinSchemas.unwrap(p.schema()) instanceof EnumSchema e
        && e.type() == PrimitiveType.STRING) {
      return renderEnum(p.name(), e);
    }
    if (schemas.isRecord(p.schema())) {
      return renderDataClass(p.name(), p.schema(), unions.membershipOf(p.raw()));
    }
    if (unions.isSealed(p.raw())) {
      return renderUnion(p.name(), unions.discriminator(p.raw()));
    }
    return renderAlias(p.raw(), p.name(), p.schema());
  }

  /**
   * A data class, or a plain class for an option with no property left. An option of a sealed union
   * takes the union's serial name and supertypes, and omits the discriminator property, which the
   * sealed interface reads.
   */
  private ModelFile renderDataClass(
      String name, Schema schema, Optional<KotlinUnions.Membership> membership) {
    Set<String> fileImports = new TreeSet<>();
    fileImports.add(SERIALIZABLE);
    Use use = new Use(fileImports, null);
    KotlinSchemas.Props props = schemas.props(schema);
    Set<String> members = new HashSet<>();
    List<Property> properties = new ArrayList<>();
    for (var entry : props.properties().entrySet()) {
      String raw = entry.getKey();
      if (membership.isPresent() && raw.equals(membership.get().discriminator())) {
        continue;
      }
      Schema property = entry.getValue();
      boolean optional = !props.required().contains(raw) || nullable(property);
      String type =
          typeBody(property, name + KotlinNames.typeName(raw), use) + (optional ? "?" : "");
      String member = KotlinNames.unique(KotlinNames.memberName(raw), members);
      boolean hasSerialName = !member.replace("`", "").equals(raw);
      if (hasSerialName) {
        fileImports.add(SERIAL_NAME);
      }
      properties.add(new Property(hasSerialName, KotlinNames.literal(raw), member, type, optional));
    }
    String serialName = membership.map(m -> KotlinNames.literal(m.value())).orElse(null);
    if (serialName != null) {
      fileImports.add(SERIAL_NAME);
    }
    List<Supertype> supertypes = membership.map(this::supertypes).orElse(List.of());
    var view =
        new ModelView(
            modelPackage,
            importsOf(fileImports),
            new DataClass(name, serialName, properties, supertypes),
            null);
    return new ModelFile(name, templates.render("model.kt", view));
  }

  /** The sealed interfaces that an option implements, in document order. */
  private List<Supertype> supertypes(KotlinUnions.Membership membership) {
    List<String> names = membership.unions().stream().map(topNames::get).toList();
    List<Supertype> out = new ArrayList<>();
    for (int i = 0; i < names.size(); i++) {
      out.add(new Supertype(names.get(i), i == 0, i == names.size() - 1));
    }
    return out;
  }

  /** A sealed interface that reads its options by the discriminator property. */
  private ModelFile renderUnion(String name, String discriminator) {
    var view =
        new UnionView(
            modelPackage,
            List.of(EXPERIMENTAL, SERIALIZABLE, JSON_CLASS_DISCRIMINATOR),
            name,
            KotlinNames.literal(discriminator));
    return new ModelFile(name, templates.render("model-union.kt", view));
  }

  private ModelFile renderAlias(String raw, String name, Schema schema) {
    Set<String> fileImports = new TreeSet<>();
    String target = aliasBody(KotlinSchemas.unwrap(schema), name, new Use(fileImports, raw));
    var view = new ModelView(modelPackage, importsOf(fileImports), null, new Alias(name, target));
    return new ModelFile(name, templates.render("model.kt", view));
  }

  private ModelFile renderEnum(String name, EnumSchema e) {
    Set<String> used = new HashSet<>(Set.of(COMPANION));
    List<String> values = e.values().stream().distinct().toList();
    List<EnumEntry> entries = new ArrayList<>();
    for (int i = 0; i < values.size(); i++) {
      String raw = values.get(i);
      entries.add(
          new EnumEntry(
              KotlinNames.literal(raw),
              KotlinNames.unique(KotlinNames.typeName(raw), used),
              i == values.size() - 1));
    }
    var view = new EnumView(modelPackage, List.of(SERIAL_NAME, SERIALIZABLE), name, entries);
    return new ModelFile(name, templates.render("model-enum.kt", view));
  }

  /**
   * The right-hand side of a typealias. An array or a typed map holds its items or values under the
   * alias's own name, so that they get files named {@code {Alias}Item} or {@code {Alias}Value}.
   */
  private String aliasBody(Schema schema, String name, Use use) {
    return switch (schema) {
      case ArraySchema a -> "List<" + type(a.items(), name + "Item", use) + ">";
      case ObjectSchema o when o.additionalProperties() != null ->
          "Map<String, " + type(o.additionalProperties(), name + "Value", use) + ">";
      default -> typeBody(schema, name, use);
    };
  }

  private String type(Schema schema, String hint, Use use) {
    return typeBody(schema, hint, use) + (nullable(schema) ? "?" : "");
  }

  /** {@link #type} without the {@code ?}, as a typealias takes it. */
  private String typeBody(Schema schema, String hint, Use use) {
    return switch (schema) {
      case PrimitiveSchema p -> scalar(p.type(), p.format());
      case EnumSchema e ->
          e.type() == PrimitiveType.STRING ? namedType(hint, e, use) : scalar(e.type(), null);
      case RefSchema r -> reference(r.name(), use);
      case ArraySchema a -> "List<" + type(a.items(), hint, use) + ">";
      case ObjectSchema o ->
          schemas.isRecord(o) ? namedType(hint, o, use) : openObject(o, hint, use);
      case AllOfSchema a -> {
        if (a.parts().size() == 1) {
          yield typeBody(a.parts().get(0), hint, use);
        }
        yield schemas.isRecord(a) ? namedType(hint, a, use) : json(use);
      }
      case OneOfSchema u -> json(use);
    };
  }

  /** An object with no properties: a map of its additional properties, or any JSON. */
  private String openObject(ObjectSchema o, String hint, Use use) {
    if (o.additionalProperties() == null) {
      return json(use);
    }
    return "Map<String, " + type(o.additionalProperties(), hint, use) + ">";
  }

  /**
   * The Kotlin name of an inline type, claimed for a file. Its file is rendered later, by {@link
   * #files}.
   */
  private String namedType(String hint, Schema schema, Use use) {
    if (recursiveNames.containsKey(schema)) {
      return modelRef(recursiveNames.get(schema), use);
    }
    boolean recursive = containsItself(schema);
    String name = claim(Objects.requireNonNull(hint, "hint"));
    if (++inlineTypes > MAX_INLINE_TYPES) {
      throw new IllegalStateException(
          "more than " + MAX_INLINE_TYPES + " inline types; the last one claimed was " + name);
    }
    if (recursive) {
      recursiveNames.put(schema, name);
    }
    pending.add(new Pending(null, name, schema));
    return modelRef(name, use);
  }

  /**
   * Whether an inline schema contains itself: walking the inline schemas that its rendering expands
   * into reaches a schema equal to it. Equality, not identity, matters, since a copy of the same
   * schema elsewhere in the document expands the same way. The walk keeps a visited set, so it ends
   * on mutually recursive input too.
   */
  private boolean containsItself(Schema schema) {
    Set<Schema> seen = new HashSet<>();
    Deque<Schema> todo = new ArrayDeque<>(expansion(schema));
    while (!todo.isEmpty()) {
      Schema next = todo.pop();
      if (next.equals(schema)) {
        return true;
      }
      if (seen.add(next)) {
        todo.addAll(expansion(next));
      }
    }
    return false;
  }

  /**
   * The schemas that rendering {@code schema} expands into. The properties come from {@link
   * KotlinSchemas#props}, the same merge that {@link #renderDataClass} renders, so the walk and the
   * rendering cannot disagree. A ref is followed only where {@code props} merges it, and otherwise
   * ends the walk, since it names a top-level type that is rendered on its own.
   */
  private List<Schema> expansion(Schema schema) {
    return switch (schema) {
      case ArraySchema a -> List.of(a.items());
      case AllOfSchema a when a.parts().size() == 1 -> List.of(a.parts().get(0));
      case ObjectSchema o when o.properties().isEmpty() ->
          o.additionalProperties() == null ? List.of() : List.of(o.additionalProperties());
      case ObjectSchema o -> List.copyOf(schemas.props(o).properties().values());
      case AllOfSchema a -> List.copyOf(schemas.props(a).properties().values());
      default -> List.of();
    };
  }

  /**
   * The Kotlin name of a top-level schema. A reference inside an alias that leads back to the same
   * alias becomes {@code JsonElement}, since Kotlin rejects a cycle of typealiases.
   */
  private String reference(String raw, Use use) {
    if (use.alias() != null && reaches(raw, use.alias())) {
      return json(use);
    }
    return modelRef(topNames.get(raw), use);
  }

  private String modelRef(String name, Use use) {
    use.imports().add(modelPackage + "." + name);
    return name;
  }

  private String json(Use use) {
    use.imports().add(JSON_ELEMENT);
    return "JsonElement";
  }

  /** Whether the alias {@code from} leads back to the alias {@code to} through other aliases. */
  private boolean reaches(String from, String to) {
    Set<String> seen = new HashSet<>();
    Deque<String> todo = new ArrayDeque<>(aliasRefs(from));
    while (!todo.isEmpty()) {
      String candidate = todo.pop();
      if (candidate.equals(to)) {
        return true;
      }
      if (seen.add(candidate)) {
        todo.addAll(aliasRefs(candidate));
      }
    }
    return false;
  }

  /** The names that a top-level schema's alias body refers to directly, without a class between. */
  private List<String> aliasRefs(String raw) {
    List<String> out = new ArrayList<>();
    collectAliasRefs(schemas.find(raw), out);
    return out;
  }

  private void collectAliasRefs(Schema schema, List<String> out) {
    switch (schema) {
      case RefSchema r -> out.add(r.name());
      case ArraySchema a -> collectAliasRefs(a.items(), out);
      case ObjectSchema o when !schemas.isRecord(o) && o.additionalProperties() != null ->
          collectAliasRefs(o.additionalProperties(), out);
      case AllOfSchema a when a.parts().size() == 1 -> collectAliasRefs(a.parts().get(0), out);
      default -> {}
    }
  }

  /** Whether a schema is nullable, directly or through the refs that it names. */
  boolean nullable(Schema schema) {
    return nullable(schema, new HashSet<>());
  }

  /** Whether a schema is nullable, or a reference to a nullable schema, through other refs. */
  private boolean nullable(Schema schema, Set<String> seen) {
    return switch (schema) {
      case RefSchema r ->
          r.nullable() || (seen.add(r.name()) && nullable(schemas.find(r.name()), seen));
      case AllOfSchema a when a.parts().size() == 1 ->
          a.nullable() || nullable(a.parts().get(0), seen);
      default -> schema.nullable();
    };
  }

  /** Claims a Kotlin type name, made unique, for the rest of the run. */
  private String claim(String name) {
    String unique = KotlinNames.safeTypeName(name, taken);
    taken.add(unique);
    return unique;
  }

  /** The imports of a file, without the models of its own package, which need none. */
  private List<String> importsOf(Set<String> fileImports) {
    return fileImports.stream().filter(i -> !i.startsWith(modelPackage + ".")).toList();
  }

  /** The Kotlin type of a scalar: {@code Int} for an int32, {@code Long} for other integers. */
  static String scalar(PrimitiveType type, String format) {
    return switch (type) {
      case STRING -> "String";
      case INTEGER -> "int32".equals(format) ? "Int" : "Long";
      case NUMBER -> "Double";
      case BOOLEAN -> "Boolean";
    };
  }
}
