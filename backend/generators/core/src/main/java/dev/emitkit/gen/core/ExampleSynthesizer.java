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
 * one. Refs expand at most three levels deep; a deeper ref is {@code {}}.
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
  public static String toJson(Object value) {
    return Json.write(value) + "\n";
  }

  private Object sample(Schema schema, int refDepth) {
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
      case RefSchema r -> {
        @Nullable Schema target = schemas.get(r.name());
        yield target == null || refDepth >= MAX_REF_DEPTH
            ? new LinkedHashMap<String, Object>()
            : sample(target, refDepth + 1);
      }
      case OneOfSchema o -> o.options().isEmpty() ? null : sample(o.options().getFirst(), refDepth);
      case AllOfSchema a -> merge(a.parts(), refDepth);
    };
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
