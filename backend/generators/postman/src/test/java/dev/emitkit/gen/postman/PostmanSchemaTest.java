package dev.emitkit.gen.postman;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.InputFormat;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.PackageNames;
import dev.emitkit.gen.core.fixtures.FixtureSpecs;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PostmanSchemaTest {

  private static final JsonSchema SCHEMA = load();

  private static JsonSchema load() {
    try (var in =
        PostmanSchemaTest.class.getResourceAsStream("/postman/collection.v2.1.0.schema.json")) {
      return JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V4).getSchema(in);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"petstore", "auth-schemes", "multi-tag", "pagination", "enums"})
  void collectionValidatesAgainstPostmanSchema(String fixture) {
    var json =
        new PostmanGenerator()
            .generate(FixtureSpecs.load(fixture), ctx()).stream()
                .filter(f -> f.path().endsWith("collection.json"))
                .findFirst()
                .orElseThrow()
                .content();
    assertThat(SCHEMA.validate(json, InputFormat.JSON)).isEmpty();
  }

  @Test
  void schemaRejectsObjectStyleAuth_soTheCheckProvesSomething() {
    var bad =
        "{\"info\":{\"name\":\"x\",\"schema\":\"https://schema.getpostman.com/json/collection/v2.1.0/collection.json\"},"
            + "\"item\":[{\"name\":\"r\",\"request\":{\"method\":\"GET\",\"url\":\"http://x\",\"auth\":{\"type\":\"bearer\",\"bearer\":{\"token\":\"t\"}}}}]}";
    assertThat(SCHEMA.validate(bad, InputFormat.JSON)).isNotEmpty();
  }

  private static GeneratorContext ctx() {
    return new GeneratorContext(
        ".emitkit/",
        "1.2.3",
        new PackageNames(null, "pets", null, null, null),
        List.of(),
        Optional.empty());
  }
}
