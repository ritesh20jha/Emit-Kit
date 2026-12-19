package dev.emitkit.gen.typescriptsdk;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.PackageNames;
import dev.emitkit.gen.core.fixtures.FixtureSpecs;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.parse.SpecParser;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TypeScriptSdkNamesTest {

  @Test
  void clientClass_isTheNameTheSdkExports() {
    var model = FixtureSpecs.load("petstore");
    var client =
        content(
            new TypeScriptSdkGenerator().generate(model, ctx()), "sdk/typescript/src/client.ts");
    assertThat(client).contains("export class " + TypeScriptSdkNames.clientClass(model) + " ");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "petstore",
        "multi-tag",
        "reserved-words",
        "no-operation-ids",
        "bookshelf",
        "enums"
      })
  void resourcesAndMethods_matchTheGeneratedSdk(String fixture) {
    var model = FixtureSpecs.load(fixture);
    var files = new TypeScriptSdkGenerator().generate(model, ctx());
    var client = content(files, "sdk/typescript/src/client.ts");
    var resources = TypeScriptSdkNames.resources(model);
    assertThat(resources).isNotEmpty();
    for (var resource : resources) {
      assertThat(client).contains("readonly " + resource.member() + ": ");
      var file = content(files, "sdk/typescript/src/resources/" + resource.file() + ".ts");
      for (var method : resource.methods()) {
        assertThat(file).contains("  async " + method.name() + "(");
      }
    }
    assertThat(resources.stream().flatMap(r -> r.methods().stream()).count())
        .isEqualTo(model.operations().size());
  }

  @Test
  void sameResourceTags_shareOneEntry() {
    var model =
        parse(
            """
            openapi: 3.1.0
            info:
              title: Test
              version: 1.0.0
            tags:
              - name: Pets
              - name: pets
            paths:
              /a:
                get:
                  operationId: listA
                  tags: [Pets]
                  responses:
                    '200':
                      description: ok
              /b:
                get:
                  operationId: listB
                  tags: [pets]
                  responses:
                    '200':
                      description: ok
            """);

    var resources = TypeScriptSdkNames.resources(model);
    assertThat(resources).hasSize(1);
    assertThat(resources.get(0).tags()).containsExactly("Pets", "pets");
    assertThat(resources.get(0).methods())
        .extracting(TypeScriptSdkNames.SdkMethod::name)
        .containsExactly("listA", "listB");
  }

  @Test
  void duplicateMethodNames_getNumericSuffix_likeTheSdk() {
    var model =
        parse(
            """
            openapi: 3.1.0
            info:
              title: Test
              version: 1.0.0
            paths:
              /a:
                get:
                  operationId: get-pet
                  tags: [pets]
                  responses:
                    '200':
                      description: ok
              /b:
                get:
                  operationId: get_pet
                  tags: [pets]
                  responses:
                    '200':
                      description: ok
            """);

    var resources = TypeScriptSdkNames.resources(model);
    assertThat(resources).hasSize(1);
    assertThat(resources.get(0).methods())
        .extracting(TypeScriptSdkNames.SdkMethod::name)
        .containsExactly("getPet", "getPet2");
  }

  @Test
  void sdkPackageName_scopedAndUnscopedAndEmptyScope() {
    assertThat(
            TypeScriptSdkNames.sdkPackageName(
                new PackageNames("acme", "petstore-sdk", null, null, null)))
        .isEqualTo("@acme/petstore-sdk");
    assertThat(
            TypeScriptSdkNames.sdkPackageName(
                new PackageNames(null, "petstore-sdk", null, null, null)))
        .isEqualTo("petstore-sdk");
    assertThat(
            TypeScriptSdkNames.sdkPackageName(
                new PackageNames("", "petstore-sdk", null, null, null)))
        .isEqualTo("petstore-sdk");
  }

  @Test
  void literal_escapesQuotesAndLineSeparators() {
    assertThat(TypeScriptSdkNames.literal("a\"b\u2028")).isEqualTo("\"a\\\"b\\u2028\"");
  }

  private static ApiModel parse(String yaml) {
    var result = new SpecParser().parse(yaml);
    assertThat(result.errors()).isEmpty();
    return result.model();
  }

  private static String content(List<GeneratedFile> files, String suffix) {
    return files.stream()
        .filter(f -> f.path().endsWith(suffix))
        .findFirst()
        .orElseThrow(() -> new AssertionError("missing file ending with " + suffix))
        .content();
  }

  private static GeneratorContext ctx() {
    return new GeneratorContext(
        ".emitkit/",
        "1.2.3",
        new PackageNames("acme", "petstore-sdk", null, null, null),
        List.of("typescript"),
        Optional.empty());
  }
}
