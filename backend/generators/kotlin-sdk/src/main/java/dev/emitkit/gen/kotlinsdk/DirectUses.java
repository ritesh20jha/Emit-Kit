package dev.emitkit.gen.kotlinsdk;

import dev.emitkit.spec.model.AllOfSchema;
import dev.emitkit.spec.model.ArraySchema;
import dev.emitkit.spec.model.EnumSchema;
import dev.emitkit.spec.model.ObjectSchema;
import dev.emitkit.spec.model.OneOfSchema;
import dev.emitkit.spec.model.Operation;
import dev.emitkit.spec.model.Parameter;
import dev.emitkit.spec.model.PrimitiveSchema;
import dev.emitkit.spec.model.RefSchema;
import dev.emitkit.spec.model.Schema;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * The option classes that the SDK encodes as themselves. A request body or a parameter whose schema
 * reaches an option class directly sends it on its own, and kotlinx writes the discriminator only
 * when the static type is the sealed interface. So the union of such a class stays a JsonElement,
 * and the class keeps every property it has. A class reached as an option of a union is not a use
 * of its own, and neither is a part merged into another class by an allOf.
 */
final class DirectUses {

  /** A schema reached at one position: a ref by name, and whether it is an option of a union. */
  private record Visit(String name, boolean option) {}

  private final KotlinSchemas schemas;
  private final Set<String> optionClasses;
  private final Set<String> direct = new HashSet<>();
  private final Set<Visit> visited = new HashSet<>();

  /**
   * The schemas whose properties are already merged and walked. The walk of a schema does not
   * depend on where it was reached from, so each is walked once. Identity, not equality, since an
   * inline allOf that merges its own ref reaches the same instance again.
   */
  private final Set<Schema> expanded = Collections.newSetFromMap(new IdentityHashMap<>());

  private DirectUses(KotlinSchemas schemas, Set<String> optionClasses) {
    this.schemas = schemas;
    this.optionClasses = optionClasses;
  }

  /**
   * The option classes, out of {@code optionClasses}, that a request body or a parameter schema of
   * {@code operations} uses directly.
   */
  static Set<String> of(
      KotlinSchemas schemas, Set<String> optionClasses, List<Operation> operations) {
    if (optionClasses.isEmpty()) {
      return Set.of();
    }
    DirectUses walk = new DirectUses(schemas, optionClasses);
    for (Operation operation : operations) {
      if (operation.requestBody() != null) {
        walk.walk(operation.requestBody().schema(), false);
      }
      for (Parameter parameter : operation.parameters()) {
        walk.walk(parameter.schema(), false);
      }
    }
    return walk.direct;
  }

  /** Walks a schema at a position that is an option when {@code option} holds. */
  private void walk(Schema schema, boolean option) {
    switch (schema) {
      case RefSchema r -> walkRef(r.name(), option);
      case ObjectSchema o -> {
        if (schemas.isRecord(o)) {
          walkProperties(o);
        } else if (o.additionalProperties() != null) {
          walk(o.additionalProperties(), false);
        }
      }
      case ArraySchema a -> walk(a.items(), false);
      case AllOfSchema a -> {
        if (a.parts().size() == 1) {
          walk(a.parts().get(0), option);
        } else {
          walkProperties(a);
        }
      }
      case PrimitiveSchema p -> {}
      case EnumSchema e -> {}
      // An inline union renders as a JsonElement, so nothing below it is sent typed.
      case OneOfSchema u -> {}
    }
  }

  private void walkRef(String name, boolean option) {
    if (!visited.add(new Visit(name, option))) {
      return;
    }
    Schema target = schemas.find(name);
    if (schemas.isRecord(target)) {
      if (!option && optionClasses.contains(name)) {
        direct.add(name);
      }
      walkProperties(target);
    } else if (KotlinSchemas.unwrap(target) instanceof OneOfSchema union
        && union.discriminator() != null) {
      // The options of a discriminated union are walked as options, so they are not direct uses.
      for (Schema member : union.options()) {
        walk(member, true);
      }
    } else {
      walk(target, option);
    }
  }

  private void walkProperties(Schema schema) {
    if (!expanded.add(schema)) {
      return;
    }
    schemas.props(schema).properties().values().forEach(property -> walk(property, false));
  }
}
