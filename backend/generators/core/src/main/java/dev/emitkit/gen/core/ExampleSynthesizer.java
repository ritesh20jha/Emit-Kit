package dev.emitkit.gen.core;

import dev.emitkit.spec.model.AllOfSchema;
import dev.emitkit.spec.model.ArraySchema;
import dev.emitkit.spec.model.EnumSchema;
import dev.emitkit.spec.model.ObjectSchema;
import dev.emitkit.spec.model.OneOfSchema;
import dev.emitkit.spec.model.Operation;
import dev.emitkit.spec.model.PrimitiveSchema;
import dev.emitkit.spec.model.RefSchema;
import dev.emitkit.spec.model.RequestBody;
import dev.emitkit.spec.model.Response;
import dev.emitkit.spec.model.Schema;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * Builds a deterministic sample value for a schema, so every generator that shows an example
 * produces the same bytes for the same spec. A spec's own example always wins over a synthesized
 * one. Refs expand at most three levels deep; a deeper ref is {@code {}}, except a ref to a
 * primitive or enum schema, which always expands because a leaf cannot recurse. A oneOf sample
 * carries its first option's discriminator value.
 */
public final class ExampleSynthesizer {

  /** How many refs a sample expands before it stops and writes {@code {}}. */
  private static final int MAX_REF_DEPTH = 3;

  private final Map<String, Schema> schemas;

  public ExampleSynthesizer(Map<String, Schema> schemas) {
    this.schemas = Map.copyOf(schemas);
  }

  /** The request body's example, else a sample of its schema. Empty when there is no body. */
  public Optional<Object> requestExample(Operation op) {
    @Nullable RequestBody body = op.requestBody();
    if (body == null) {
      return Optional.empty();
    }
    return Optional.ofNullable(body.example() != null ? body.example() : synthesize(body.schema()));
  }

  /**
   * The example of the response with {@code status}, else a sample of its schema. Empty when the
   * status is absent or the response has neither an example nor a schema.
   */
  public Optional<Object> responseExample(Operation op, String status) {
    @Nullable Response response = op.responses().get(status);
    if (response == null) {
      return Optional.empty();
    }
    if (response.example() != null) {
      return Optional.of(response.example());
    }
    @Nullable Schema schema = response.schema();
    return schema == null ? Optional.empty() : Optional.ofNullable(synthesize(schema));
  }

  /** A sample value of {@code schema}. Null only for an enum with no values or an empty oneOf. */
  public @Nullable Object synthesize(Schema schema) {
    return sample(schema, 0);
  }

  /** {@code value} as pretty-printed JSON, with a trailing newline. */
  public static String toJson(@Nullable Object value) {
    return Json.write(value) + "\n";
  }

  private @Nullable Object sample(Schema schema, int refDepth) {
    return switch (schema) {
      case PrimitiveSchema p -> primitive(p);
      case EnumSchema e -> e.values().isEmpty() ? null : enumValue(e);
      case ObjectSchema o -> {
        var out = new LinkedHashMap<String, Object>();
        o.properties().forEach((k, v) -> out.put(k, sample(v, refDepth)));
        yield out;
      }
      // singletonList, not List.of: the item may be null (an empty enum), and List.of rejects null.
      case ArraySchema a -> Collections.singletonList(sample(a.items(), refDepth));
      case RefSchema r -> refSample(r, refDepth);
      case OneOfSchema o -> oneOfSample(o, refDepth);
      case AllOfSchema a -> merge(a.parts(), refDepth);
    };
  }

  /**
   * A ref expands its target. Past the depth cut only a leaf still expands: a primitive or enum
   * cannot recurse, so it is never cut.
   */
  private Object refSample(RefSchema r, int refDepth) {
    @Nullable Schema target = schemas.get(r.name());
    if (target == null) {
      return new LinkedHashMap<String, Object>();
    }
    if (target instanceof PrimitiveSchema || target instanceof EnumSchema) {
      return sample(target, refDepth);
    }
    return refDepth >= MAX_REF_DEPTH
        ? new LinkedHashMap<String, Object>()
        : sample(target, refDepth + 1);
  }

  /**
   * The first option's sample. When that option is a ref under a discriminated oneOf, the sample
   * carries the discriminator value that names the option.
   */
  private @Nullable Object oneOfSample(OneOfSchema o, int refDepth) {
    if (o.options().isEmpty()) {
      return null;
    }
    Schema first = o.options().getFirst();
    @Nullable Object sampled = sample(first, refDepth);
    @Nullable String discriminator = o.discriminator();
    if (discriminator == null
        || !(first instanceof RefSchema r)
        || !(sampled instanceof Map<?, ?> map)) {
      return sampled;
    }
    @Nullable String value = discriminatorValue(o.mapping(), discriminator, r);
    if (value == null) {
      return sampled;
    }
    var out = new LinkedHashMap<String, Object>();
    map.forEach((k, v) -> out.put(String.valueOf(k), v));
    out.put(discriminator, value);
    return out;
  }

  /**
   * The discriminator value that names one option: the first mapping key that maps to it, else the
   * single value its target's discriminator enum allows (null, since the sample already holds it),
   * else the schema name. Mirrors {@code JavaTypeRenderer.subtypeNames}.
   */
  private @Nullable String discriminatorValue(
      Map<String, String> mapping, String discriminator, RefSchema r) {
    for (var entry : mapping.entrySet()) {
      if (entry.getValue().equals(r.name())) {
        return entry.getKey();
      }
    }
    if (schemas.get(r.name()) instanceof ObjectSchema target
        && target.properties().get(discriminator) instanceof EnumSchema e
        && e.values().size() == 1) {
      return null;
    }
    return r.name();
  }

  /** The parts' samples merged in order; a later key overwrites an earlier one. */
  private Map<String, Object> merge(List<Schema> parts, int refDepth) {
    var out = new LinkedHashMap<String, Object>();
    for (Schema part : parts) {
      if (sample(part, refDepth) instanceof Map<?, ?> map) {
        map.forEach((k, v) -> out.put(String.valueOf(k), v));
      }
    }
    return out;
  }

  private static Object primitive(PrimitiveSchema p) {
    return switch (p.type()) {
      case STRING -> stringSample(p.format());
      case INTEGER -> 1;
      case NUMBER -> 1.0;
      case BOOLEAN -> true;
    };
  }

  private static String stringSample(@Nullable String format) {
    return switch (format == null ? "" : format) {
      case "date-time" -> "2026-01-01T00:00:00Z";
      case "date" -> "2026-01-01";
      case "uuid" -> "00000000-0000-4000-8000-000000000000";
      case "email" -> "user@example.com";
      case "uri", "url" -> "https://example.com/";
      default -> "string";
    };
  }

  /** The first enum value, parsed as the enum's type. Kept as a string when it does not parse. */
  private static Object enumValue(EnumSchema e) {
    String first = e.values().getFirst();
    try {
      return switch (e.type()) {
        case STRING -> first;
        case INTEGER -> parseInteger(first);
        case NUMBER -> Double.parseDouble(first);
        case BOOLEAN -> Boolean.parseBoolean(first);
      };
    } catch (NumberFormatException ex) {
      return first;
    }
  }

  private static Object parseInteger(String text) {
    try {
      return Integer.parseInt(text);
    } catch (NumberFormatException ex) {
      return Long.parseLong(text);
    }
  }
}
