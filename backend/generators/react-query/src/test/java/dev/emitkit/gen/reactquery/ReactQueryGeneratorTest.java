package dev.emitkit.gen.reactquery;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.gen.core.FileKind;
import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.GeneratorId;
import dev.emitkit.gen.core.PackageNames;
import dev.emitkit.gen.core.fixtures.FixtureSpecs;
import dev.emitkit.gen.core.golden.GoldenFiles;
import dev.emitkit.gen.typescriptsdk.TypeScriptSdkNames;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.parse.SpecParser;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ReactQueryGeneratorTest {

  private static final String ROOT = ".emitkit/sdk/typescript-react-query/";
  private final ReactQueryGenerator generator = new ReactQueryGenerator();

  @ParameterizedTest
  @ValueSource(strings = {"petstore", "multi-tag", "auth-schemes"})
  void matchesGolden(String fixture) {
    GoldenFiles.assertMatches(fixture, generator.generate(FixtureSpecs.load(fixture), ctx()));
  }

  @Test
  void outputIsByteStable() {
    var model = FixtureSpecs.load("petstore");
    assertThat(generator.generate(model, ctx())).isEqualTo(generator.generate(model, ctx()));
  }

  @Test
  void idIsREACT_QUERY() {
    assertThat(generator.id()).isEqualTo(GeneratorId.REACT_QUERY);
  }

  @Test
  void getOperation_becomesUseQuery() {
    var hooks =
        content(generator.generate(FixtureSpecs.load("petstore"), ctx()), "src/hooks/pets.ts");
    assertThat(hooks).contains("export function useListPetsQuery(");
  }

  @Test
  void postOperation_becomesUseMutation() {
    var hooks =
        content(generator.generate(FixtureSpecs.load("petstore"), ctx()), "src/hooks/pets.ts");
    assertThat(hooks).contains("export function useCreatePetMutation(");
  }

  @ParameterizedTest
  @ValueSource(strings = {"petstore", "multi-tag", "reserved-words", "bookshelf"})
  void hooksUseTheSdksOwnNames(String fixture) {
    var model = FixtureSpecs.load(fixture);
    var files = generator.generate(model, ctx());
    for (var resource : TypeScriptSdkNames.resources(model)) {
      var hooks = content(files, "src/hooks/" + resource.file() + ".ts");
      for (var method : resource.methods()) {
        assertThat(hooks)
            .contains("client." + resource.member() + "." + method.name() + "(...args)");
      }
    }
  }

  @Test
  void keysFactory_onePerResource_withAllKey() {
    var keys = content(generator.generate(FixtureSpecs.load("petstore"), ctx()), "src/keys.ts");
    assertThat(keys)
        .contains("export const petsKeys = {")
        .contains("all: [\"pets\"] as const,")
        .contains(
            "listPets: (args: Parameters<PetstoreClient[\"pets\"][\"listPets\"]>) =>"
                + " [\"pets\", \"listPets\", args] as const,");
  }

  @Test
  void invalidateHelper_perResource() {
    var hooks =
        content(generator.generate(FixtureSpecs.load("petstore"), ctx()), "src/hooks/pets.ts");
    assertThat(hooks)
        .contains("export function invalidatePets(queryClient: QueryClient): Promise<void>")
        .contains("queryClient.invalidateQueries({ queryKey: petsKeys.all });");
  }

  @Test
  void duplicateHookNames_getNumericSuffix() {
    var model =
        parse(
            """
            openapi: 3.1.0
            info: { title: Test, version: 1.0.0 }
            paths:
              /a: { get: { operationId: get-item, tags: [alpha], responses: { '200': { description: ok } } } }
              /b: { get: { operationId: get_item, tags: [beta], responses: { '200': { description: ok } } } }
            """);
    var files = generator.generate(model, ctx());
    assertThat(content(files, "src/hooks/alpha.ts")).contains("export function useGetItemQuery(");
    assertThat(content(files, "src/hooks/beta.ts")).contains("export function useGetItem2Query(");
  }

  @Test
  void methodNamedAll_keepsTheAllKeyAndTakesTheNextFreeKeyName() {
    var model =
        parse(
            """
            openapi: 3.1.0
            info: { title: Test, version: 1.0.0 }
            paths:
              /a: { get: { operationId: all, tags: [pets], responses: { '200': { description: ok } } } }
              /b: { get: { operationId: all2, tags: [pets], responses: { '200': { description: ok } } } }
            """);
    var files = generator.generate(model, ctx());
    assertThat(content(files, "src/keys.ts"))
        .contains("all: [\"pets\"] as const,")
        .contains(
            "all3: (args: Parameters<TestClient[\"pets\"][\"all\"]>) =>"
                + " [\"pets\", \"all\", args] as const,")
        .contains("all2: (args: Parameters<TestClient[\"pets\"][\"all2\"]>) =>");
    assertThat(content(files, "src/hooks/pets.ts"))
        .contains("queryKey: petsKeys.all3(args),")
        .contains("queryKey: petsKeys.all2(args),");
  }

  @Test
  void clientNamedQueryClient_importsTanStacksTypeUnderAnAlias() {
    var model =
        parse(
            """
            openapi: 3.1.0
            info: { title: Query, version: 1.0.0 }
            paths:
              /a: { get: { operationId: listA, tags: [pets], responses: { '200': { description: ok } } } }
            """);
    var hooks = content(generator.generate(model, ctx()), "src/hooks/pets.ts");
    assertThat(hooks)
        .contains("type QueryClient as TanStackQueryClient } from \"@tanstack/react-query\";")
        .contains("import type { QueryClient } from \"@acme/petstore-sdk\";")
        .contains("invalidatePets(queryClient: TanStackQueryClient): Promise<void>");
  }

  @Test
  void tagAndOperationNamesWithQuotes_areEscapedAsLiterals() {
    var model =
        parse(
            """
            openapi: 3.1.0
            info: { title: Test, version: 1.0.0 }
            paths:
              /a: { get: { operationId: 'a"b', tags: ['a"b'], responses: { '200': { description: ok } } } }
            """);
    var keys = content(generator.generate(model, ctx()), "src/keys.ts");
    assertThat(keys).contains("all: [\"a\\\"b\"] as const,");
  }

  @Test
  void indexReExportsEveryFile() {
    var model = FixtureSpecs.load("multi-tag");
    var index = content(generator.generate(model, ctx()), "src/index.ts");
    assertThat(index).contains("export * from \"./keys.js\";");
    for (var resource : TypeScriptSdkNames.resources(model)) {
      assertThat(index).contains("export * from \"./hooks/" + resource.file() + ".js\";");
    }
  }

  @Test
  void packageJson_dependsOnSdkAtSameVersion() {
    var pkg = content(generator.generate(FixtureSpecs.load("petstore"), ctx()), "package.json");
    assertThat(pkg)
        .contains("\"name\": \"@acme/petstore-sdk-react-query\"")
        .contains("\"@acme/petstore-sdk\": \"1.2.3\"");
  }

  @Test
  void packageJson_pinsReactQueryExactly() {
    var pkg = content(generator.generate(FixtureSpecs.load("petstore"), ctx()), "package.json");
    assertThat(pkg).contains("\"@tanstack/react-query\": \"5.62.7\"");
  }

  @Test
  void modelWithNoOperations_emitsPackageFilesAndAnEmptyIndex() {
    var model = parse("openapi: 3.1.0\ninfo: { title: Empty, version: 1.0.0 }\npaths: {}\n");
    var files = generator.generate(model, ctx());
    assertThat(files).allSatisfy(f -> assertThat(f.kind()).isEqualTo(FileKind.GENERATED));
    assertThat(files)
        .extracting(GeneratedFile::path)
        .containsExactlyInAnyOrder(
            ROOT + "package.json",
            ROOT + "tsconfig.json",
            ROOT + "README.md",
            ROOT + "src/keys.ts",
            ROOT + "src/index.ts");
    assertThat(content(files, "src/keys.ts")).contains("export {};").doesNotContain("Keys =");
    assertThat(content(files, "src/index.ts")).isEqualTo("export * from \"./keys.js\";\n");
  }

  private static ApiModel parse(String yaml) {
    var result = new SpecParser().parse(yaml);
    assertThat(result.errors()).isEmpty();
    return result.model();
  }

  private static String content(List<GeneratedFile> files, String relative) {
    return files.stream()
        .filter(f -> f.path().equals(ROOT + relative))
        .findFirst()
        .orElseThrow(() -> new AssertionError("missing file " + relative))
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
