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
import dev.emitkit.spec.naming.Language;
import dev.emitkit.spec.naming.NameStrategy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Kotlin types for an API's schemas, and the files under {@code model/} that declare them. Every
 * top-level schema gets a file: an object or allOf with properties becomes a data class, a string
 * enum an enum class, and anything else a typealias. An inline object with properties or an inline
 * string enum gets a file too, named after its owner and property. A caller asks for each type it
 * needs with {@link #type}, then calls {@link #files} once.
 */
final class KotlinTypeRenderer {

  static final String JSON_ELEMENT = "kotlinx.serialization.json.JsonElement";
  static final String SERIALIZABLE = "kotlinx.serialization.Serializable";
  static final String SERIAL_NAME = "kotlinx.serialization.SerialName";

  /**
   * The serialization plugin gives each enum class a companion object, so no entry may take this
   * name.
   */
  private static final String COMPANION = "Companion";

  /** A model file: its simple name and its full text. */
  record ModelFile(String name, String content) {}

  /** A type to render: its raw schema name, or null when inline, its Kotlin name and schema. */
  private record Pending(String raw, String name, Schema schema) {}

  /** Where a type's text lands: the imports its file needs, and the alias being defined, if any. */
  private record Use(Set<String> imports, String alias) {}

  /** The properties of an object or allOf schema, with the parts of an allOf merged in. */
  private record Props(Map<String, Schema> properties, Set<String> required) {}

  /** The view of a {@code model.kt} data class or typealias. */
  record ModelView(String packageName, List<String> imports, DataClass dataClass, Alias alias) {
    boolean hasImports() {
      return !imports.isEmpty();
    }
  }

  record DataClass(String name, List<Property> properties) {}

  /** A data class property. {@code optional} properties are nullable and default to null. */
  record Property(
      boolean hasSerialName, String serialName, String name, String type, boolean optional) {}

  record Alias(String name, String target) {}

  /** The view of a {@code model-enum.kt} enum class. */
  record EnumView(String packageName, List<String> imports, String name, List<EnumEntry> entries) {
    boolean hasImports() {
      return !imports.isEmpty();
    }
  }

  /**
   * An enum entry: its wire value and its Kotlin name, both as Kotlin source. {@code last} entries
   * are not followed by a blank line.
   */
  record EnumEntry(String literal, String member, boolean last) {}

  private final Map<String, Schema> schemas;
  private final String modelPackage;
  private final Templates templates;
  private final NameStrategy names = NameStrategy.forLanguage(Language.KOTLIN);
  private final Map<String, String> topNames = new LinkedHashMap<>();
  private final Set<String> taken = new HashSet<>();
  private final List<Pending> pending = new ArrayList<>();
  private final List<ModelFile> files = new ArrayList<>();

  /** The name of each inline schema that contains itself, so that it is named once. */
  private final Map<Schema, String> recursiveNames = new HashMap<>();

  private int next;

  /**
   * Names every top-level schema before any inline type is named. {@code taken} starts with the
   * client name and the name of each resource class, so that no model takes one of them.
   */
  KotlinTypeRenderer(ApiModel model, String packageName, String clientName, Templates templates) {
    this.schemas = model.schemas();
    this.modelPackage = packageName + ".model";
    this.templates = templates;
    taken.add(clientName);
    for (Operation operation : model.operations()) {
      taken.add(names.type(operation.tag()) + "Api");
    }
    for (var entry : schemas.entrySet()) {
      String name = claim(names.type(entry.getKey()));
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
    return type(schema, hint, new Use(imports, null));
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
    if (unwrap(p.schema()) instanceof EnumSchema e && e.type() == PrimitiveType.STRING) {
      return renderEnum(p.name(), e);
    }
    if (isRecord(p.schema())) {
      return renderDataClass(p.name(), p.schema());
    }
    return renderAlias(p.raw(), p.name(), p.schema());
  }

  private ModelFile renderDataClass(String name, Schema schema) {
    Set<String> fileImports = new TreeSet<>();
    fileImports.add(SERIALIZABLE);
    Use use = new Use(fileImports, null);
    Props props = propsOf(schema);
    Set<String> members = new HashSet<>();
    List<Property> properties = new ArrayList<>();
    for (var entry : props.properties().entrySet()) {
      String raw = entry.getKey();
      Schema property = entry.getValue();
      boolean optional = !props.required().contains(raw) || nullable(property);
      String type = typeBody(property, name + names.type(raw), use) + (optional ? "?" : "");
      String member = unique(names.member(raw), members);
      boolean hasSerialName = !member.replace("`", "").equals(raw);
      if (hasSerialName) {
        fileImports.add(SERIAL_NAME);
      }
      properties.add(new Property(hasSerialName, KotlinNames.literal(raw), member, type, optional));
    }
    var view =
        new ModelView(modelPackage, importsOf(fileImports), new DataClass(name, properties), null);
    return new ModelFile(name, templates.render("model.kt", view));
  }

  private ModelFile renderAlias(String raw, String name, Schema schema) {
    Set<String> fileImports = new TreeSet<>();
    String target = aliasBody(unwrap(schema), name, new Use(fileImports, raw));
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
              KotlinNames.literal(raw), unique(names.type(raw), used), i == values.size() - 1));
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
      case ObjectSchema o -> isRecord(o) ? namedType(hint, o, use) : openObject(o, hint, use);
      case AllOfSchema a -> {
        if (a.parts().size() == 1) {
          yield typeBody(a.parts().get(0), hint, use);
        }
        yield isRecord(a) ? namedType(hint, a, use) : json(use);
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
    boolean recursive = containsItself(schema);
    if (recursive && recursiveNames.containsKey(schema)) {
      return modelRef(recursiveNames.get(schema), use);
    }
    String name = claim(Objects.requireNonNull(hint, "hint"));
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
   * The inline schemas that rendering {@code schema} expands into: its property values, its items,
   * its additional values, and the content of the allOf parts it merges. A ref that names another
   * type is left out, but the ref of an allOf that merges is followed to the object it names.
   */
  private List<Schema> expansion(Schema schema) {
    List<Schema> out = new ArrayList<>();
    switch (schema) {
      case ObjectSchema o when o.properties().isEmpty() -> addInline(out, o.additionalProperties());
      case ObjectSchema o -> o.properties().values().forEach(p -> addInline(out, p));
      case ArraySchema a -> addInline(out, a.items());
      case AllOfSchema a when a.parts().size() == 1 -> addInline(out, a.parts().get(0));
      case AllOfSchema a -> {
        for (Schema part : a.parts()) {
          if (part instanceof RefSchema r) {
            Schema target = target(r.name());
            if (target instanceof ObjectSchema || target instanceof AllOfSchema) {
              out.add(target);
            }
          } else {
            out.add(part);
          }
        }
      }
      default -> {}
    }
    return out;
  }

  /**
   * Adds {@code schema} unless it is absent or a ref, since a ref names a type rather than
   * expanding.
   */
  private static void addInline(List<Schema> out, Schema schema) {
    if (schema != null && !(schema instanceof RefSchema)) {
      out.add(schema);
    }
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
    collectAliasRefs(target(raw), out);
    return out;
  }

  private void collectAliasRefs(Schema schema, List<String> out) {
    switch (schema) {
      case RefSchema r -> out.add(r.name());
      case ArraySchema a -> collectAliasRefs(a.items(), out);
      case ObjectSchema o when !isRecord(o) && o.additionalProperties() != null ->
          collectAliasRefs(o.additionalProperties(), out);
      case AllOfSchema a when a.parts().size() == 1 -> collectAliasRefs(a.parts().get(0), out);
      default -> {}
    }
  }

  private boolean nullable(Schema schema) {
    return nullable(schema, new HashSet<>());
  }

  /** Whether a schema is nullable, or a reference to a nullable schema, through other refs. */
  private boolean nullable(Schema schema, Set<String> seen) {
    return switch (schema) {
      case RefSchema r -> r.nullable() || (seen.add(r.name()) && nullable(target(r.name()), seen));
      case AllOfSchema a when a.parts().size() == 1 ->
          a.nullable() || nullable(a.parts().get(0), seen);
      default -> schema.nullable();
    };
  }

  /** Whether a schema becomes a data class: an object or allOf with at least one property. */
  private boolean isRecord(Schema schema) {
    return switch (schema) {
      case ObjectSchema o -> !o.properties().isEmpty();
      case AllOfSchema a ->
          a.parts().size() == 1 ? isRecord(a.parts().get(0)) : !propsOf(a).properties().isEmpty();
      default -> false;
    };
  }

  /** The schema an allOf with one part stands for, through any number of such wrappers. */
  private static Schema unwrap(Schema schema) {
    Schema inner = schema;
    while (inner instanceof AllOfSchema a && a.parts().size() == 1) {
      inner = a.parts().get(0);
    }
    return inner;
  }

  /** The properties of an object or allOf schema, with the parts of an allOf merged in. */
  private Props propsOf(Schema schema) {
    Map<String, Schema> properties = new LinkedHashMap<>();
    Set<String> required = new LinkedHashSet<>();
    collect(schema, properties, required, new HashSet<>());
    return new Props(properties, required);
  }

  /**
   * Adds the properties of {@code schema}. {@code seen} holds the refs already merged, so a cycle
   * ends.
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

  private Schema target(String raw) {
    Schema schema = schemas.get(raw);
    if (schema == null) {
      throw new IllegalArgumentException("no schema named " + raw);
    }
    return schema;
  }

  /** Claims a Kotlin type name, made unique, for the rest of the run. */
  private String claim(String name) {
    String unique = KotlinNames.safeTypeName(name, taken);
    taken.add(unique);
    return unique;
  }

  /**
   * {@code member} made unique among {@code used}: an underscore is added until the name, without
   * backticks, is new. A keyword is backticked again.
   */
  private String unique(String member, Set<String> used) {
    String bare = member.replace("`", "");
    while (!used.add(bare)) {
      bare += "_";
    }
    return names.isReserved(bare) ? "`" + bare + "`" : bare;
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
