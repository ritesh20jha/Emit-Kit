package dev.emitkit.gen.core;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.gen.core.fixtures.FixtureSpecs;
import dev.emitkit.spec.model.ArraySchema;
import dev.emitkit.spec.model.RefSchema;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
}
