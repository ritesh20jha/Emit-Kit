package dev.emitkit.gen.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.spec.model.AllOfSchema;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.ArraySchema;
import dev.emitkit.spec.model.EnumSchema;
import dev.emitkit.spec.model.Info;
import dev.emitkit.spec.model.ObjectSchema;
import dev.emitkit.spec.model.OneOfSchema;
import dev.emitkit.spec.model.Operation;
import dev.emitkit.spec.model.PrimitiveSchema;
import dev.emitkit.spec.model.PrimitiveType;
import dev.emitkit.spec.model.RefSchema;
import dev.emitkit.spec.model.Schema;
import dev.emitkit.spec.model.SecurityScheme;
import dev.emitkit.spec.model.SecurityScheme.Kind;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TestExamplesTest {

  @Test
  void primitivesUseTheFixedTable() {
    assertThat(example(prim(PrimitiveType.STRING, null))).isEqualTo("x");
    assertThat(example(prim(PrimitiveType.INTEGER, null))).isEqualTo(1L);
    assertThat(example(prim(PrimitiveType.NUMBER, null))).isEqualTo(1.5);
    assertThat(example(prim(PrimitiveType.BOOLEAN, null))).isEqualTo(true);
    assertThat(example(prim(PrimitiveType.STRING, "date"))).isEqualTo("2024-01-01");
    assertThat(example(prim(PrimitiveType.STRING, "date-time"))).isEqualTo("2024-01-01T00:00:00Z");
    assertThat(example(prim(PrimitiveType.STRING, "uuid")))
        .isEqualTo("00000000-0000-0000-0000-000000000001");
  }

  @Test
  void otherStringFormatsAreX() {
    assertThat(example(prim(PrimitiveType.STRING, "email"))).isEqualTo("x");
    assertThat(example(prim(PrimitiveType.INTEGER, "int64"))).isEqualTo(1L);
  }

  @Test
  void enumsTakeTheFirstValueAsTheirOwnType() {
    assertThat(example(new EnumSchema(PrimitiveType.STRING, List.of("red", "green"), false, null)))
        .isEqualTo("red");
    assertThat(example(new EnumSchema(PrimitiveType.INTEGER, List.of("3", "4"), false, null)))
        .isEqualTo(3L);
    assertThat(example(new EnumSchema(PrimitiveType.NUMBER, List.of("2.5"), false, null)))
        .isEqualTo(2.5);
    assertThat(example(new EnumSchema(PrimitiveType.BOOLEAN, List.of("false"), false, null)))
        .isEqualTo(false);
  }

  @Test
  void arraysHoldOneItem() {
    assertThat(example(new ArraySchema(prim(PrimitiveType.INTEGER, null), false, null)))
        .isEqualTo(List.of(1L));
  }

  @Test
  void objectsHoldOnlyTheirRequiredPropertiesInSchemaOrder() {
    var properties = new LinkedHashMap<String, Schema>();
    properties.put("b", prim(PrimitiveType.INTEGER, null));
    properties.put("a", prim(PrimitiveType.STRING, null));
    properties.put("c", prim(PrimitiveType.BOOLEAN, null));
    var object = new ObjectSchema(properties, Set.of("a", "b"), null, false, null);
    var value = (Map<?, ?>) example(object);
    assertThat(keys(value)).containsExactly("b", "a");
    assertThat(value.get("b")).isEqualTo(1L);
  }

  @Test
  void objectsWithoutPropertiesAreEmptyMaps() {
    assertThat(example(new ObjectSchema(Map.of(), Set.of(), null, false, null)))
        .isEqualTo(Map.of());
    var additional = prim(PrimitiveType.STRING, null);
    assertThat(example(new ObjectSchema(Map.of(), Set.of(), additional, false, null)))
        .isEqualTo(Map.of());
  }

  @Test
  void refsFollowTheNamedSchema() {
    var model = model(Map.of("Pet", named("name")));
    assertThat(example(new RefSchema("Pet", false, null), model)).isEqualTo(Map.of("name", "x"));
  }

  @Test
  void refToAMissingSchemaIsNull() {
    assertThat(example(new RefSchema("Node/properties/id", false, null), model(Map.of()))).isNull();
  }

  @Test
  void oneOfWithoutDiscriminatorUsesTheFirstOption() {
    var oneOf =
        new OneOfSchema(
            List.of(prim(PrimitiveType.INTEGER, null), prim(PrimitiveType.STRING, null)),
            null,
            false,
            null);
    assertThat(example(oneOf)).isEqualTo(1L);
  }

  @Test
  void oneOfWithMappingUsesTheFirstMappedSchemaWithItsDiscriminatorValue() {
    var model =
        model(
            Map.of(
                "Cat", named("name"),
                "Dog", named("name")));
    var oneOf =
        new OneOfSchema(
            List.of(new RefSchema("Cat", false, null), new RefSchema("Dog", false, null)),
            "kind",
            false,
            null,
            orderedMapping("dog", "Dog", "cat", "Cat"));
    assertThat(example(oneOf, model)).isEqualTo(Map.of("name", "x", "kind", "dog"));
  }

  @Test
  void oneOfWithDiscriminatorAndNoMappingNamesTheFirstRefOption() {
    var model = model(Map.of("Cat", named("name")));
    var oneOf =
        new OneOfSchema(
            List.of(new RefSchema("Cat", false, null), prim(PrimitiveType.STRING, null)),
            "kind",
            false,
            null);
    assertThat(example(oneOf, model)).isEqualTo(Map.of("name", "x", "kind", "Cat"));
  }

  @Test
  void allOfMergesObjectPartsInOrderAndIgnoresOtherParts() {
    var first = objectWith("a", prim(PrimitiveType.STRING, null));
    var second = objectWith("a", prim(PrimitiveType.INTEGER, null));
    var allOf =
        new AllOfSchema(List.of(first, prim(PrimitiveType.BOOLEAN, null), second), false, null);
    assertThat(example(allOf)).isEqualTo(Map.of("a", 1L));
  }

  @Test
  void recursiveArrayOfItselfIsAnEmptyList() {
    var children = new ArraySchema(new RefSchema("Node", false, null), false, null);
    var model = model(Map.of("Node", objectWith("children", children)));
    assertThat(example(new RefSchema("Node", false, null), model))
        .isEqualTo(Map.of("children", List.of()));
  }

  @Test
  void recursiveRefOutsideAnArrayIsNull() {
    var model = model(Map.of("Node", objectWith("parent", new RefSchema("Node", false, null))));
    var value = (Map<?, ?>) example(new RefSchema("Node", false, null), model);
    assertThat(keys(value)).containsExactly("parent");
    assertThat(value.get("parent")).isNull();
  }

  @Test
  void nullableSchemasKeepTheirNonNullExample() {
    assertThat(example(prim(PrimitiveType.STRING, null, true))).isEqualTo("x");
  }

  @Test
  void credentialSchemeIsTheLoneSchemeOfALoneAlternativeWhenItIsBearerBasicOrHeaderKey() {
    var bearer = new SecurityScheme("bearer", Kind.HTTP, null, null, "Bearer");
    var basic = new SecurityScheme("basic", Kind.HTTP, null, null, "basic");
    var header = new SecurityScheme("key", Kind.API_KEY, "header", "X-Key", null);
    var model = secured(bearer, basic, header);
    assertThat(TestExamples.credentialScheme(operation(List.of(List.of("bearer"))), model))
        .isEqualTo(bearer);
    assertThat(TestExamples.credentialScheme(operation(List.of(List.of("basic"))), model))
        .isEqualTo(basic);
    assertThat(TestExamples.credentialScheme(operation(List.of(List.of("key"))), model))
        .isEqualTo(header);
  }

  @Test
  void credentialSchemeIsNullForSchemesATestCannotSend() {
    var model =
        secured(
            new SecurityScheme("query", Kind.API_KEY, "query", "api_key", null),
            new SecurityScheme("cookie", Kind.API_KEY, "cookie", "sid", null),
            new SecurityScheme("digest", Kind.HTTP, null, null, "digest"),
            new SecurityScheme("oauth", Kind.OAUTH2, null, null, null),
            new SecurityScheme("oidc", Kind.OPENID_CONNECT, null, null, null));
    for (String name : List.of("query", "cookie", "digest", "oauth", "oidc")) {
      assertThat(TestExamples.credentialScheme(operation(List.of(List.of(name))), model))
          .as(name)
          .isNull();
    }
  }

  @Test
  void credentialSchemeIsNullWithoutASingleAlternativeOfASingleScheme() {
    var model =
        secured(
            new SecurityScheme("bearer", Kind.HTTP, null, null, "bearer"),
            new SecurityScheme("basic", Kind.HTTP, null, null, "basic"));
    assertThat(TestExamples.credentialScheme(operation(List.of()), model)).isNull();
    assertThat(TestExamples.credentialScheme(operation(List.of(List.of())), model)).isNull();
    assertThat(
            TestExamples.credentialScheme(
                operation(List.of(List.of("bearer"), List.of("basic"))), model))
        .isNull();
    assertThat(TestExamples.credentialScheme(operation(List.of(List.of("bearer", "basic"))), model))
        .isNull();
    assertThat(TestExamples.credentialScheme(operation(List.of(List.of("missing"))), model))
        .isNull();
  }

  @Test
  void statusOfIsThreeDigitStatusesAndATwoXXRangeIs200() {
    assertThat(TestExamples.statusOf("201")).isEqualTo(201);
    assertThat(TestExamples.statusOf("204")).isEqualTo(204);
    assertThat(TestExamples.statusOf("2XX")).isEqualTo(200);
    assertThat(TestExamples.statusOf("default")).isEqualTo(200);
  }

  @Test
  void credentialHeaderIsTheHeaderAndValueAGeneratedTestExpects() {
    assertThat(
            TestExamples.credentialHeader(
                new SecurityScheme("bearer", Kind.HTTP, null, null, "Bearer")))
        .isEqualTo(new TestExamples.CredentialHeader("authorization", "Bearer test-token"));
    assertThat(
            TestExamples.credentialHeader(
                new SecurityScheme("basic", Kind.HTTP, null, null, "basic")))
        .isEqualTo(new TestExamples.CredentialHeader("authorization", "Basic dTpw"));
    assertThat(
            TestExamples.credentialHeader(
                new SecurityScheme("key", Kind.API_KEY, "header", "X-Api-Key", null)))
        .isEqualTo(new TestExamples.CredentialHeader("x-api-key", "test-key"));
  }

  @Test
  void credentialHeaderRefusesASchemeNoTestPassesACredentialFor() {
    assertThatThrownBy(() ->
            TestExamples.credentialHeader(
                new SecurityScheme("oauth", Kind.OAUTH2, null, null, null)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  /** A mapping in the order given, which {@code Map.of} does not keep. */
  private static Map<String, String> orderedMapping(String... pairs) {
    var mapping = new LinkedHashMap<String, String>();
    for (int i = 0; i < pairs.length; i += 2) {
      mapping.put(pairs[i], pairs[i + 1]);
    }
    return mapping;
  }

  /** An operation whose effective security requirement is {@code requirements}. */
  private static Operation operation(List<List<String>> requirements) {
    return new Operation(
        "listItems",
        false,
        "get",
        "/items",
        "items",
        null,
        null,
        List.of(),
        null,
        Map.of(),
        List.of(),
        false,
        requirements);
  }

  /** A model declaring {@code schemes}, keyed by their names. */
  private static ApiModel secured(SecurityScheme... schemes) {
    var byName = new LinkedHashMap<String, SecurityScheme>();
    for (SecurityScheme scheme : schemes) {
      byName.put(scheme.name(), scheme);
    }
    return new ApiModel(
        new Info("Examples", "1.0.0", null, null),
        List.of(),
        byName,
        List.of(),
        List.of(),
        Map.of());
  }

  private static List<String> keys(Map<?, ?> map) {
    return map.keySet().stream().map(String::valueOf).toList();
  }

  private static Object example(Schema schema) {
    return example(schema, model(Map.of()));
  }

  private static Object example(Schema schema, ApiModel model) {
    return TestExamples.example(schema, model);
  }

  private static PrimitiveSchema prim(PrimitiveType type, String format) {
    return prim(type, format, false);
  }

  private static PrimitiveSchema prim(PrimitiveType type, String format, boolean nullable) {
    return new PrimitiveSchema(type, format, nullable, null);
  }

  /** An object whose one required property, a string, is {@code name}. */
  private static ObjectSchema named(String name) {
    return objectWith(name, prim(PrimitiveType.STRING, null));
  }

  /** An object with one required property. */
  private static ObjectSchema objectWith(String name, Schema schema) {
    return new ObjectSchema(Map.of(name, schema), Set.of(name), null, false, null);
  }

  private static ApiModel model(Map<String, Schema> schemas) {
    return new ApiModel(
        new Info("Examples", "1.0.0", null, null),
        List.of(),
        Map.of(),
        List.of(),
        List.of(),
        schemas);
  }
}
