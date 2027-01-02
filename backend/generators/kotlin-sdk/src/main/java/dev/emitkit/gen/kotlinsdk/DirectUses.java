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
import dev.emitkit.spec.model.RequestBody;
import dev.emitkit.spec.model.Schema;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * The option classes that the SDK encodes under their own type. Such a class, reached where its own
 * type is encoded, is a direct use: kotlinx writes the discriminator only when the static type is
 * the sealed interface, so the union of such a class stays a JsonElement, and the class keeps every
 * property it has. The walk starts at the JSON body and the parameters that the SDK sends ({@link
 * SentRequest}). A whole body that is an option, or a list of options, is not a direct use: the
 * resource passes the union as the type argument, so the discriminator is written. A class reached
 * as an option of a union is not a use of its own, and neither is a part merged into another class
 * by an allOf.
 */
final class DirectUses {

  /**
   * Where a schema is sent. {@code WHOLE} is the body itself, {@code ITEM} an item of a body that
   * is a list, {@code NESTED} anything encoded inside a value or a parameter, and {@code OPTION} an
   * option of a union. Only {@code NESTED} makes an option class a direct use.
   */
  private enum Place {
    WHOLE,
    ITEM,
    NESTED,
    OPTION
  }

  /** A schema reached at one place: a ref by name. */
  private record Visit(String name, Place place) {}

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
   * The option classes, out of {@code optionClasses}, that a JSON body or a sent parameter of
   * {@code operations} uses directly.
   */
  static Set<String> of(
      KotlinSchemas schemas, Set<String> optionClasses, List<Operation> operations) {
    if (optionClasses.isEmpty()) {
      return Set.of();
    }
    DirectUses walk = new DirectUses(schemas, optionClasses);
    for (Operation operation : operations) {
      RequestBody body = SentRequest.jsonBody(operation);
      if (body != null) {
        walk.walk(body.schema(), Place.WHOLE);
      }
      for (Parameter parameter : SentRequest.parameters(operation)) {
        walk.walk(parameter.schema(), Place.NESTED);
      }
    }
    return walk.direct;
  }

  /** Walks a schema at a place. An alias or a one-part allOf keeps the place it has. */
  private void walk(Schema schema, Place place) {
    switch (schema) {
      case RefSchema r -> walkRef(r.name(), place);
      case ObjectSchema o -> {
        if (schemas.isRecord(o)) {
          walkProperties(o);
        } else if (o.additionalProperties() != null) {
          walk(o.additionalProperties(), Place.NESTED);
        }
      }
      case ArraySchema a -> walk(a.items(), place == Place.WHOLE ? Place.ITEM : Place.NESTED);
      case AllOfSchema a -> {
        if (a.parts().size() == 1) {
          walk(a.parts().get(0), place);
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

  private void walkRef(String name, Place place) {
    if (!visited.add(new Visit(name, place))) {
      return;
    }
    Schema target = schemas.find(name);
    if (schemas.isRecord(target)) {
      if (place == Place.NESTED && optionClasses.contains(name)) {
        direct.add(name);
      }
      walkProperties(target);
    } else if (KotlinSchemas.unwrap(target) instanceof OneOfSchema union
        && union.discriminator() != null) {
      // The options of a discriminated union are walked as options, so they are not direct uses.
      for (Schema member : union.options()) {
        walk(member, Place.OPTION);
      }
    } else {
      walk(target, place);
    }
  }

  private void walkProperties(Schema schema) {
    if (!expanded.add(schema)) {
      return;
    }
    schemas.props(schema).properties().values().forEach(property -> walk(property, Place.NESTED));
  }
}
