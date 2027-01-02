package dev.emitkit.gen.kotlinsdk;

import dev.emitkit.spec.model.AllOfSchema;
import dev.emitkit.spec.model.ObjectSchema;
import dev.emitkit.spec.model.RefSchema;
import dev.emitkit.spec.model.Schema;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * The top-level schemas of one model, read the way the Kotlin renderer reads them: which schemas
 * become data classes, and the properties of an object or allOf once its parts are merged.
 */
final class KotlinSchemas {

  /** The properties of an object or allOf schema, with the parts of an allOf merged in. */
  record Props(Map<String, Schema> properties, Set<String> required) {}

  private final Map<String, Schema> byName;

  KotlinSchemas(Map<String, Schema> byName) {
    this.byName = byName;
  }

  /** The names of the top-level schemas, in document order. */
  Set<String> names() {
    return byName.keySet();
  }

  /** The top-level schema named {@code raw}; throws when there is none. */
  Schema find(String raw) {
    Schema schema = byName.get(raw);
    if (schema == null) {
      throw new IllegalArgumentException("no schema named " + raw);
    }
    return schema;
  }

  /** The schema an allOf with one part stands for, through any number of such wrappers. */
  static Schema unwrap(Schema schema) {
    Schema inner = schema;
    while (inner instanceof AllOfSchema a && a.parts().size() == 1) {
      inner = a.parts().get(0);
    }
    return inner;
  }

  /**
   * The schema that {@code schema} stands for once its allOf wrappers and the refs to top-level
   * names are followed. Null when those refs form a cycle.
   */
  Schema resolve(Schema schema) {
    Set<String> seen = new HashSet<>();
    Schema current = unwrap(schema);
    while (current instanceof RefSchema ref) {
      if (!seen.add(ref.name())) {
        return null;
      }
      current = unwrap(find(ref.name()));
    }
    return current;
  }

  /** Whether a schema becomes a data class: an object or allOf with at least one property. */
  boolean isRecord(Schema schema) {
    return switch (schema) {
      case ObjectSchema o -> !o.properties().isEmpty();
      case AllOfSchema a ->
          a.parts().size() == 1 ? isRecord(a.parts().get(0)) : !props(a).properties().isEmpty();
      default -> false;
    };
  }

  /** The properties of an object or allOf schema, with the parts of an allOf merged in. */
  Props props(Schema schema) {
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
          collect(find(r.name()), properties, required, seen);
        }
      }
      default -> {}
    }
  }

  /**
   * The top-level class that a ref to {@code raw} resolves to: the schema itself when it becomes a
   * data class, else the ref that it wraps, followed through alias refs and one-part allOfs. Null
   * when that leads to anything else, or to a name that does not exist.
   */
  String classOf(String raw) {
    Set<String> seen = new HashSet<>();
    String current = raw;
    while (seen.add(current)) {
      Schema schema = byName.get(current);
      if (schema == null) {
        return null;
      }
      if (isRecord(schema)) {
        return current;
      }
      if (!(unwrap(schema) instanceof RefSchema ref)) {
        return null;
      }
      current = ref.name();
    }
    return null;
  }
}
