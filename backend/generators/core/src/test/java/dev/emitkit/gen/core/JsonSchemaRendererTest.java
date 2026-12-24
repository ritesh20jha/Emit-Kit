package dev.emitkit.gen.core;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.gen.core.fixtures.FixtureSpecs;
import dev.emitkit.spec.model.ArraySchema;
import dev.emitkit.spec.model.ObjectSchema;
import dev.emitkit.spec.model.PrimitiveSchema;
import dev.emitkit.spec.model.PrimitiveType;
import dev.emitkit.spec.model.RefSchema;
import dev.emitkit.spec.model.Schema;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class JsonSchemaRendererTest {

  @Test
  @SuppressWarnings("unchecked")
  void movedRenderer_keepsModelOrderAndRefInlining() {
    var model = FixtureSpecs.load("petstore");
    var list =
        new JsonSchemaRenderer(model.schemas())
            .render(new ArraySchema(new RefSchema("Pet", false, null), false, null), null);
    var pet = (Map<String, Object>) list.get("items");
    assertThat(pet).containsKey("properties");
    assertThat(pet).doesNotContainKey("$ref");
    var properties = (Map<String, Object>) pet.get("properties");
    assertThat(properties.keySet()).containsExactly("id", "name", "tag");
  }

  @Test
  void json_writesTwoSpaceIndentAndKeepsMapOrder() {
    var value = new LinkedHashMap<String, Object>();
    value.put("b", List.of(1, 2));
    value.put("a", Map.of());
    assertThat(Json.write(value)).isEqualTo("{\n  \"b\": [\n    1,\n    2\n  ],\n  \"a\": {}\n}");
  }

  private static final String PREFIX = "#/components/schemas/";

  /** A Pet object with a Node property that refers back to itself. */
  private static Map<String, Schema> referenceSchemas() {
    var schemas = new LinkedHashMap<String, Schema>();
    schemas.put("Pet", new PrimitiveSchema(PrimitiveType.STRING, null, false, null));
    schemas.put(
        "Node",
        new ObjectSchema(
            Map.of("next", new RefSchema("Node", false, null)), Set.of(), null, false, null));
    return schemas;
  }

  @Test
  @SuppressWarnings("unchecked")
  void referencing_keepsNestedRefs() {
    var schemas = referenceSchemas();
    var renderer = JsonSchemaRenderer.referencing(schemas, PREFIX);
    var owner =
        renderer.render(
            new ObjectSchema(
                Map.of("pet", new RefSchema("Pet", false, null)), Set.of(), null, false, null),
            null);
    assertThat((Map<String, Object>) ((Map<String, Object>) owner.get("properties")).get("pet"))
        .isEqualTo(Map.of("$ref", PREFIX + "Pet"));

    var list =
        renderer.render(new ArraySchema(new RefSchema("Pet", false, null), false, null), null);
    assertThat(list.get("items")).isEqualTo(Map.of("$ref", PREFIX + "Pet"));
  }

  @Test
  void referencing_escapesPointerTokens() {
    var schemas = new LinkedHashMap<String, Schema>();
    schemas.put("a/b~c", new PrimitiveSchema(PrimitiveType.STRING, null, false, null));
    var renderer = JsonSchemaRenderer.referencing(schemas, PREFIX);
    assertThat(renderer.render(new RefSchema("a/b~c", false, null), null))
        .isEqualTo(Map.of("$ref", "#/components/schemas/a~1b~0c"));
  }

  @Test
  void referencing_nullableRefIsAnyOfWithNull() {
    var renderer = JsonSchemaRenderer.referencing(referenceSchemas(), PREFIX);
    assertThat(renderer.render(new RefSchema("Pet", true, null), null))
        .isEqualTo(
            Map.of("anyOf", List.of(Map.of("$ref", PREFIX + "Pet"), Map.of("type", "null"))));
  }

  @Test
  @SuppressWarnings("unchecked")
  void referencing_recursiveSchemaKeepsRef() {
    var schemas = referenceSchemas();
    var renderer = JsonSchemaRenderer.referencing(schemas, PREFIX);
    var node = renderer.render(schemas.get("Node"), null);
    assertThat((Map<String, Object>) ((Map<String, Object>) node.get("properties")).get("next"))
        .isEqualTo(Map.of("$ref", PREFIX + "Node"));
  }

  @Test
  void referencing_unknownRefIsEmpty() {
    var renderer = JsonSchemaRenderer.referencing(referenceSchemas(), PREFIX);
    assertThat(renderer.render(new RefSchema("Missing", false, null), null)).isEmpty();
  }
}
