package dev.emitkit.gen.core;

import dev.emitkit.spec.model.AllOfSchema;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.ArraySchema;
import dev.emitkit.spec.model.EnumSchema;
import dev.emitkit.spec.model.ObjectSchema;
import dev.emitkit.spec.model.OneOfSchema;
import dev.emitkit.spec.model.Operation;
import dev.emitkit.spec.model.PrimitiveSchema;
import dev.emitkit.spec.model.RefSchema;
import dev.emitkit.spec.model.Schema;
import dev.emitkit.spec.model.SecurityScheme;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * The example values that generated tests send and expect, as a language-neutral tree: {@code
 * String}, {@code Long}, {@code Double}, {@code Boolean}, {@code null}, {@code List} and
 * insertion-ordered {@code Map}. Each generator renders the tree as its own literal.
 *
 * <p>The values are fixed: a string is {@code "x"} unless its format says otherwise (date,
 * date-time and uuid), an integer is {@code 1}, a number {@code 1.5}, a boolean {@code true}, an
 * enum its first value, an array one example item, and an object its required properties only, in
 * schema order. Other edges:
 *
 * <ul>
 *   <li>An enum takes the type of its values: integer as {@code Long}, number as {@code Double},
 *       boolean as {@code Boolean}, string as {@code String}.
 *   <li>A ref is the example of the schema it names. A name the model does not declare is {@code
 *       null}.
 *   <li>A oneOf with no discriminator is the example of its first option. With a discriminator and
 *       a mapping it is the first mapped schema, with the discriminator set to that mapping key.
 *       With a discriminator and no mapping it is the first option, with the discriminator set to
 *       that option's ref name when it is a ref.
 *   <li>An allOf merges the object examples of its parts in order, later keys winning. A part that
 *       is not an object is ignored.
 *   <li>An object with no properties is an empty map.
 *   <li>A ref already being expanded gives an empty list when it is the items of an array, and
 *       {@code null} otherwise, so recursive schemas stop.
 *   <li>A nullable schema gets the same example as a non-nullable one.
 * </ul>
 */
public final class TestExamples {

  /** The bearer token a test passes to a client, and expects in the Authorization header. */
  public static final String TEST_TOKEN = "test-token";

  /** The API key a test passes to a client, and expects in the key's header. */
  public static final String TEST_API_KEY = "test-key";

  /** The user name of the basic credentials a test passes to a client. */
  public static final String TEST_USERNAME = "u";

  /** The password of the basic credentials a test passes to a client. */
  public static final String TEST_PASSWORD = "p";

  /**
   * A header a generated test checks a credential in: the lower-case header name and the value the
   * request must carry.
   */
  public record CredentialHeader(String name, String value) {}

  private TestExamples() {}

  /** The example value of {@code schema}, resolving refs against {@code model}. */
  public static @Nullable Object example(Schema schema, ApiModel model) {
    return value(schema, model, new HashSet<>());
  }

  /**
   * {@code value} as compact JSON with the map order kept, so a generator can write it as a
   * literal. Strings are escaped as JSON strings.
   */
  public static String json(@Nullable Object value) {
    StringBuilder out = new StringBuilder();
    write(value, out);
    return out.toString();
  }

  /**
   * The header and value a generated test expects a credential to arrive in, for a scheme that
   * {@link #credentialScheme} returns. A bearer token and basic credentials travel in the
   * Authorization header, and an API key in the header it names.
   *
   * @throws IllegalArgumentException when {@code scheme} is not one a test passes a credential for
   */
  public static CredentialHeader credentialHeader(SecurityScheme scheme) {
    if (scheme.kind() == SecurityScheme.Kind.HTTP && "bearer".equalsIgnoreCase(scheme.scheme())) {
      return new CredentialHeader("authorization", "Bearer " + TEST_TOKEN);
    }
    if (scheme.kind() == SecurityScheme.Kind.HTTP && "basic".equalsIgnoreCase(scheme.scheme())) {
      String credentials = TEST_USERNAME + ":" + TEST_PASSWORD;
      String encoded =
          Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
      return new CredentialHeader("authorization", "Basic " + encoded);
    }
    String paramName = scheme.paramName();
    if (scheme.kind() == SecurityScheme.Kind.API_KEY
        && "header".equals(scheme.in())
        && paramName != null) {
      return new CredentialHeader(paramName.toLowerCase(Locale.ROOT), TEST_API_KEY);
    }
    throw new IllegalArgumentException("no test credential for scheme " + scheme.name());
  }

  /**
   * The status code of a response, as a generated test answers with it: a three-digit status is
   * itself, and a range such as {@code 2XX} is 200.
   */
  public static int statusOf(String status) {
    return status.matches("\\d{3}") ? Integer.parseInt(status) : 200;
  }

  /**
   * The security scheme a generated test passes a credential for, or null when it passes none. An
   * operation qualifies only when its requirement has exactly one alternative holding exactly one
   * scheme, and that scheme is an HTTP bearer or basic scheme, or an apiKey sent in a header. The
   * test then checks the credential reached the request. Every other operation is called without
   * one.
   */
  public static @Nullable SecurityScheme credentialScheme(Operation op, ApiModel model) {
    var requirements = op.securityRequirements();
    if (requirements.size() != 1 || requirements.get(0).size() != 1) {
      return null;
    }
    SecurityScheme scheme = model.securitySchemes().get(requirements.get(0).get(0));
    if (scheme == null) {
      return null;
    }
    if (scheme.kind() == SecurityScheme.Kind.HTTP
        && ("bearer".equalsIgnoreCase(scheme.scheme())
            || "basic".equalsIgnoreCase(scheme.scheme()))) {
      return scheme;
    }
    if (scheme.kind() == SecurityScheme.Kind.API_KEY
        && "header".equals(scheme.in())
        && scheme.paramName() != null) {
      return scheme;
    }
    return null;
  }

  private static @Nullable Object value(Schema schema, ApiModel model, Set<String> expanding) {
    return switch (schema) {
      case PrimitiveSchema primitive -> primitive(primitive);
      case EnumSchema enumSchema -> enumValue(enumSchema);
      case ArraySchema array -> array(array, model, expanding);
      case ObjectSchema object -> object(object, model, expanding);
      case RefSchema ref -> ref(ref.name(), model, expanding);
      case OneOfSchema oneOf -> oneOf(oneOf, model, expanding);
      case AllOfSchema allOf -> allOf(allOf, model, expanding);
    };
  }

  private static Object primitive(PrimitiveSchema schema) {
    return switch (schema.type()) {
      case STRING -> stringFormat(schema.format());
      case INTEGER -> 1L;
      case NUMBER -> 1.5;
      case BOOLEAN -> true;
    };
  }

  private static String stringFormat(@Nullable String format) {
    if (format == null) {
      return "x";
    }
    return switch (format) {
      case "date" -> "2024-01-01";
      case "date-time" -> "2024-01-01T00:00:00Z";
      case "uuid" -> "00000000-0000-0000-0000-000000000001";
      default -> "x";
    };
  }

  /** The first value, typed as the enum's type. A value that does not parse stays a string. */
  private static @Nullable Object enumValue(EnumSchema schema) {
    if (schema.values().isEmpty()) {
      return null;
    }
    String first = schema.values().get(0);
    return switch (schema.type()) {
      case STRING -> first;
      case INTEGER -> parsed(first, Long::valueOf);
      case NUMBER -> parsed(first, Double::valueOf);
      case BOOLEAN -> Boolean.parseBoolean(first);
    };
  }

  private static Object parsed(String text, Function<String, Object> parse) {
    try {
      return parse.apply(text);
    } catch (NumberFormatException e) {
      return text;
    }
  }

  private static List<@Nullable Object> array(
      ArraySchema schema, ApiModel model, Set<String> expanding) {
    if (schema.items() instanceof RefSchema ref && expanding.contains(ref.name())) {
      return List.of();
    }
    return Collections.singletonList(value(schema.items(), model, expanding));
  }

  private static Map<String, @Nullable Object> object(
      ObjectSchema schema, ApiModel model, Set<String> expanding) {
    Map<String, @Nullable Object> out = new LinkedHashMap<>();
    for (Map.Entry<String, Schema> property : schema.properties().entrySet()) {
      if (schema.required().contains(property.getKey())) {
        out.put(property.getKey(), value(property.getValue(), model, expanding));
      }
    }
    return out;
  }

  private static @Nullable Object ref(String name, ApiModel model, Set<String> expanding) {
    Schema target = model.schemas().get(name);
    if (target == null || !expanding.add(name)) {
      return null;
    }
    try {
      return value(target, model, expanding);
    } finally {
      expanding.remove(name);
    }
  }

  private static @Nullable Object oneOf(OneOfSchema schema, ApiModel model, Set<String> expanding) {
    if (schema.options().isEmpty()) {
      return null;
    }
    String discriminator = schema.discriminator();
    if (discriminator == null) {
      return value(schema.options().get(0), model, expanding);
    }
    if (!schema.mapping().isEmpty()) {
      var first = schema.mapping().entrySet().iterator().next();
      return tagged(
          new RefSchema(first.getValue(), false, null),
          discriminator,
          first.getKey(),
          model,
          expanding);
    }
    Schema option = schema.options().get(0);
    String tag = option instanceof RefSchema ref ? ref.name() : null;
    return tagged(option, discriminator, tag, model, expanding);
  }

  /** The example of {@code schema} with {@code key} set to {@code tag}, when there is a tag. */
  private static @Nullable Object tagged(
      Schema schema, String key, @Nullable String tag, ApiModel model, Set<String> expanding) {
    Object example = value(schema, model, expanding);
    if (tag == null || !(example instanceof Map<?, ?> map)) {
      return example;
    }
    Map<String, @Nullable Object> out = new LinkedHashMap<>();
    map.forEach((k, v) -> out.put(String.valueOf(k), v));
    out.put(key, tag);
    return out;
  }

  private static Map<String, @Nullable Object> allOf(
      AllOfSchema schema, ApiModel model, Set<String> expanding) {
    Map<String, @Nullable Object> out = new LinkedHashMap<>();
    for (Schema part : schema.parts()) {
      if (value(part, model, expanding) instanceof Map<?, ?> map) {
        map.forEach((k, v) -> out.put(String.valueOf(k), v));
      }
    }
    return out;
  }

  private static void write(@Nullable Object value, StringBuilder out) {
    switch (value) {
      case null -> out.append("null");
      case String s -> out.append(Json.quote(s));
      case Boolean b -> out.append(b);
      case Number n -> out.append(n);
      case Map<?, ?> map -> {
        out.append('{');
        boolean first = true;
        for (Map.Entry<?, ?> entry : map.entrySet()) {
          if (!first) {
            out.append(',');
          }
          out.append(Json.quote(String.valueOf(entry.getKey()))).append(':');
          write(entry.getValue(), out);
          first = false;
        }
        out.append('}');
      }
      case List<?> list -> {
        out.append('[');
        for (int i = 0; i < list.size(); i++) {
          if (i > 0) {
            out.append(',');
          }
          write(list.get(i), out);
        }
        out.append(']');
      }
      default -> throw new IllegalArgumentException("not a test value: " + value.getClass());
    }
  }
}
