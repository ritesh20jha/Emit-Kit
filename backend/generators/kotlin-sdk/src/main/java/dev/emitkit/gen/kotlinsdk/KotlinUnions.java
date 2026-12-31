package dev.emitkit.gen.kotlinsdk;

import dev.emitkit.spec.model.EnumSchema;
import dev.emitkit.spec.model.OneOfSchema;
import dev.emitkit.spec.model.Operation;
import dev.emitkit.spec.model.PrimitiveType;
import dev.emitkit.spec.model.RefSchema;
import dev.emitkit.spec.model.Schema;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The discriminated oneOf schemas that become sealed interfaces, and for each option class its wire
 * value, the discriminator property it omits and the sealed interfaces it implements. Computed
 * once, in document order: a union is sealed only when none of its options is sent on its own, and
 * each option can take the value and discriminator that the sealed unions before it have given it,
 * since a class has one serial name and omits one property.
 */
final class KotlinUnions {

  /**
   * An option class: its wire value, the discriminator property that its own class omits, and the
   * sealed interfaces it implements, in document order.
   */
  record Membership(String value, String discriminator, List<String> unions) {}

  private final KotlinSchemas schemas;

  /** The discriminator property of each sealed union, by schema name. */
  private final Map<String, String> discriminators = new HashMap<>();

  /** The membership of each option class, by schema name. */
  private final Map<String, Membership> memberships = new HashMap<>();

  KotlinUnions(KotlinSchemas schemas, List<Operation> operations) {
    this.schemas = schemas;
    Map<String, OneOfSchema> discriminated = new LinkedHashMap<>();
    Set<String> optionClasses = new HashSet<>();
    for (String raw : schemas.names()) {
      if (KotlinSchemas.unwrap(schemas.find(raw)) instanceof OneOfSchema union
          && union.discriminator() != null) {
        discriminated.put(raw, union);
        for (Schema option : union.options()) {
          String cls = option instanceof RefSchema ref ? schemas.classOf(ref.name()) : null;
          if (cls != null) {
            optionClasses.add(cls);
          }
        }
      }
    }
    Set<String> sentDirectly = DirectUses.of(schemas, optionClasses, operations);
    discriminated.forEach((raw, union) -> seal(raw, union, sentDirectly));
  }

  /** Whether the top-level schema named {@code raw} is a sealed interface. */
  boolean isSealed(String raw) {
    return discriminators.containsKey(raw);
  }

  /** The discriminator property of the sealed interface named {@code raw}. */
  String discriminator(String raw) {
    return discriminators.get(raw);
  }

  /** The membership of the option class named {@code raw}, when a sealed union lists it. */
  Optional<Membership> membershipOf(String raw) {
    return Optional.ofNullable(memberships.get(raw));
  }

  /**
   * Seals the union when its options can take their values, none is sent on its own, and each
   * option is compatible with the sealed unions before this one.
   */
  private void seal(String raw, OneOfSchema union, Set<String> sentDirectly) {
    Map<String, String> values = optionValues(union);
    if (values == null
        || values.keySet().stream().anyMatch(sentDirectly::contains)
        || !compatible(values, union.discriminator())) {
      return;
    }
    discriminators.put(raw, union.discriminator());
    for (var option : values.entrySet()) {
      Membership earlier = memberships.get(option.getKey());
      List<String> unions = new ArrayList<>(earlier == null ? List.of() : earlier.unions());
      unions.add(raw);
      memberships.put(
          option.getKey(),
          new Membership(option.getValue(), union.discriminator(), List.copyOf(unions)));
    }
  }

  /**
   * The class and wire value of each option, or null when the union cannot be sealed: it has no
   * options, an option is not a ref to a class, an option has no single value, or two options share
   * one. A repeated option counts once.
   */
  private Map<String, String> optionValues(OneOfSchema union) {
    if (union.options().isEmpty()) {
      return null;
    }
    Map<String, String> values = new LinkedHashMap<>();
    for (Schema option : union.options()) {
      if (!(option instanceof RefSchema ref)) {
        return null;
      }
      String cls = schemas.classOf(ref.name());
      if (cls == null) {
        return null;
      }
      if (values.containsKey(cls)) {
        continue;
      }
      String value = valueOf(cls, ref.name(), union);
      if (value == null) {
        return null;
      }
      values.put(cls, value);
    }
    return new HashSet<>(values.values()).size() == values.size() ? values : null;
  }

  /**
   * Whether every option is new to the sealed unions, or already has this union's value and
   * discriminator.
   */
  private boolean compatible(Map<String, String> values, String discriminator) {
    return values.entrySet().stream()
        .allMatch(option -> {
          Membership earlier = memberships.get(option.getKey());
          return earlier == null
              || (earlier.value().equals(option.getValue())
                  && earlier.discriminator().equals(discriminator));
        });
  }

  /**
   * The wire value of the option class {@code cls}, reached by the ref {@code refName}: the mapping
   * key that names it, else the single value of its discriminator property, else the name the ref
   * uses, as OpenAPI's implicit mapping does. Null when two mapping keys name it.
   */
  private String valueOf(String cls, String refName, OneOfSchema union) {
    List<String> keys =
        union.mapping().entrySet().stream()
            .filter(entry -> cls.equals(schemas.classOf(entry.getValue())))
            .map(Map.Entry::getKey)
            .toList();
    if (keys.size() > 1) {
      return null;
    }
    if (keys.size() == 1) {
      return keys.get(0);
    }
    Schema property = schemas.props(schemas.find(cls)).properties().get(union.discriminator());
    String only = property == null ? null : singleValue(property, new HashSet<>());
    return only != null ? only : refName;
  }

  /**
   * The one value of a string enum, reached through refs and one-part allOfs, or null. {@code seen}
   * holds the refs followed, so an alias cycle ends.
   */
  private String singleValue(Schema schema, Set<String> seen) {
    Schema inner = KotlinSchemas.unwrap(schema);
    if (inner instanceof RefSchema ref) {
      return seen.add(ref.name()) ? singleValue(schemas.find(ref.name()), seen) : null;
    }
    if (inner instanceof EnumSchema e && e.type() == PrimitiveType.STRING) {
      List<String> values = e.values().stream().distinct().toList();
      return values.size() == 1 ? values.get(0) : null;
    }
    return null;
  }
}
