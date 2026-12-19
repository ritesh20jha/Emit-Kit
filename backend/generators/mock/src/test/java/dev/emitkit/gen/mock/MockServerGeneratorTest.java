package dev.emitkit.gen.mock;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.gen.core.FileKind;
import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.GeneratorId;
import dev.emitkit.gen.core.PackageNames;
import dev.emitkit.gen.core.fixtures.FixtureSpecs;
import dev.emitkit.gen.core.golden.GoldenFiles;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.Info;
import dev.emitkit.spec.model.ObjectSchema;
import dev.emitkit.spec.model.OneOfSchema;
import dev.emitkit.spec.model.Operation;
import dev.emitkit.spec.model.PrimitiveSchema;
import dev.emitkit.spec.model.PrimitiveType;
import dev.emitkit.spec.model.RequestBody;
import dev.emitkit.spec.model.Response;
import dev.emitkit.spec.model.Schema;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class MockServerGeneratorTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String ROUTE_PREFIX = "  app.on(";
  private static final Pattern ROUTE_LINE =
      Pattern.compile(
          "  app\\.on\\(\"[A-Z]+\", \"(?:[^\"\\\\]|\\\\.)*\", \\(c\\) => respond\\(c, \"(?:[^\"\\\\]|\\\\.)*\"\\)\\);");

  private final MockServerGenerator generator = new MockServerGenerator();

  @ParameterizedTest
  @ValueSource(strings = {"petstore", "auth-schemes", "polymorphism", "reserved-words"})
  void matchesGolden(String fixture) {
    GoldenFiles.assertMatches(fixture, generator.generate(FixtureSpecs.load(fixture), ctx()));
  }

  @Test
  void outputIsByteStable() {
    var m = FixtureSpecs.load("petstore");
    assertThat(generator.generate(m, ctx())).isEqualTo(generator.generate(m, ctx()));
  }

  @Test
  void idIsMOCK() {
    assertThat(generator.id()).isEqualTo(GeneratorId.MOCK);
  }

  @Test
  void emitsTheNineFiles() {
    List<GeneratedFile> files = generator.generate(FixtureSpecs.load("petstore"), ctx());
    assertThat(files)
        .extracting(GeneratedFile::path)
        .containsExactlyInAnyOrder(
            ".emitkit/mock/package.json",
            ".emitkit/mock/tsconfig.json",
            ".emitkit/mock/Dockerfile",
            ".emitkit/mock/README.md",
            ".emitkit/mock/src/server.ts",
            ".emitkit/mock/src/routes.ts",
            ".emitkit/mock/src/validate.ts",
            ".emitkit/mock/src/examples.json",
            ".emitkit/mock/src/schemas.json");
    assertThat(files).allMatch(f -> f.kind() == FileKind.GENERATED);
  }

  @Test
  void examplesJson_hasOneEntryPerOperation() {
    JsonNode examples = examplesOf(FixtureSpecs.load("petstore"));
    assertThat(fieldNames(examples))
        .containsExactlyInAnyOrder("listPets", "createPet", "getPetById");
  }

  @Test
  void examplesJson_statusIsFirst2xxKey() {
    JsonNode examples = examplesOf(FixtureSpecs.load("petstore"));
    assertThat(examples.get("createPet"))
        .isEqualTo(JSON.readTree("{\"status\":201,\"body\":null}"));
    assertThat(examples.get("getPetById"))
        .isEqualTo(
            JSON.readTree(
                "{\"status\":200,\"body\":{\"id\":1,\"name\":\"string\",\"tag\":\"string\"}}"));
    assertThat(examples.get("listPets").get("status")).isEqualTo(JSON.readTree("200"));
    assertThat(examples.get("listPets").get("body"))
        .isEqualTo(JSON.readTree("[{\"id\":1,\"name\":\"string\",\"tag\":\"string\"}]"));
  }

  @Test
  void examplesJson_prefersSpecExample() {
    var pet = new ObjectSchema(Map.of("name", stringSchema()), Set.of("name"), null, false, null);
    var op =
        operation(
            "getPet", "/pets/{id}", null, responses(response("200", pet, Map.of("name", "Rex"))));
    assertThat(examplesOf(model(List.of(op), Map.of())).get("getPet"))
        .isEqualTo(JSON.readTree("{\"status\":200,\"body\":{\"name\":\"Rex\"}}"));
  }

  @Test
  void examplesJson_status2XX_is200_andNoSuccessKey_is200() {
    var wildcard =
        operation(
            "wildcard",
            "/wild",
            null,
            responses(response("2XX", stringSchema(), null), response("default", null, null)));
    var noSuccess =
        operation("noSuccess", "/none", null, responses(response("default", stringSchema(), null)));
    JsonNode examples = examplesOf(model(List.of(wildcard, noSuccess), Map.of()));
    assertThat(examples.get("wildcard"))
        .isEqualTo(JSON.readTree("{\"status\":200,\"body\":\"string\"}"));
    assertThat(examples.get("noSuccess"))
        .isEqualTo(JSON.readTree("{\"status\":200,\"body\":null}"));
  }

  @Test
  void schemasJson_onlyJsonBodies() {
    JsonNode schemas = schemasOf(FixtureSpecs.load("petstore"));
    assertThat(fieldNames(schemas)).containsExactly("createPet");
    assertThat(schemas.get("createPet").get("required")).isEqualTo(JSON.readTree("true"));
  }

  @Test
  void schemasJson_rendersOneOfAsAnyOf() {
    String json = source(generate(FixtureSpecs.load("polymorphism")), "src/schemas.json");
    JsonNode schema = JSON.readTree(json).get("createPet").get("schema");
    assertThat(schema.has("oneOf")).isFalse();
    assertThat(schema.get("anyOf").size()).isEqualTo(2);
    assertThat(json).doesNotContain("\"oneOf\"");
  }

  @Test
  void schemasJson_keepsPropertyNamesThatAreKeywords() {
    var named =
        new ObjectSchema(Map.of("oneOf", stringSchema()), Set.of("oneOf"), null, false, null);
    var composite = new OneOfSchema(List.of(named, stringSchema()), null, false, null, Map.of());
    var outer = new ObjectSchema(Map.of("oneOf", composite), Set.of(), null, false, null);
    JsonNode schema =
        schemasOf(model(List.of(bodyOperation(outer)), Map.of())).get("save").get("schema");
    JsonNode properties = schema.get("properties");
    assertThat(fieldNames(properties)).containsExactly("oneOf");
    assertThat(properties.get("oneOf").has("anyOf")).isTrue();
    assertThat(properties.get("oneOf").has("oneOf")).isFalse();
    JsonNode option = properties.get("oneOf").get("anyOf").get(0);
    assertThat(fieldNames(option.get("properties"))).containsExactly("oneOf");
    assertThat(option.get("required")).isEqualTo(JSON.readTree("[\"oneOf\"]"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "application/json",
        "application/merge-patch+json",
        "application/json; charset=utf-8",
        "application/vnd.api+json"
      })
  void schemasJson_includesJsonContentTypes(String contentType) {
    assertThat(fieldNames(schemasOf(bodyModel(contentType)))).containsExactly("save");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "multipart/form-data",
        "application/x-www-form-urlencoded",
        "text/plain",
        "application/xml"
      })
  void schemasJson_omitsNonJsonBodies(String contentType) {
    assertThat(fieldNames(schemasOf(bodyModel(contentType)))).isEmpty();
  }

  @Test
  void routesTs_hasOneRoutePerOperation() {
    for (String fixture : List.of("petstore", "big-200-ops")) {
      var model = FixtureSpecs.load(fixture);
      assertThat(routeLines(generate(model))).as(fixture).hasSize(model.operations().size());
    }
  }

  @Test
  void braceParamsBecomeColonParams() {
    String routes = source(generate(FixtureSpecs.load("petstore")), "src/routes.ts");
    assertThat(routes)
        .contains("  app.on(\"GET\", \"/pets/:petId\", (c) => respond(c, \"getPetById\"));")
        .doesNotContain("{petId}");
  }

  @Test
  void literalSegmentRoute_isRegisteredBeforeParamRoute() {
    var byId = operation("getPet", "/pets/{id}", null, responses());
    var search = operation("searchPets", "/pets/search", null, responses());
    List<String> lines = routeLines(generate(model(List.of(byId, search), Map.of())));
    assertThat(lines.get(0)).contains("\"/pets/search\"");
    assertThat(lines.get(1)).contains("\"/pets/:id\"");
  }

  @Test
  void mixedSegment_becomesOneRegexParam() {
    var ops =
        List.of(
            operation("a", "/a-{id}", null, responses()),
            operation("gen", "/v1/models/{model}:generateContent", null, responses()),
            operation("stream", "/v1/models/{model}:streamGenerateContent", null, responses()),
            operation("json", "/files/{name}.json", null, responses()));
    assertThat(pathsOf(model(ops, Map.of())))
        .containsExactlyInAnyOrder(
            "/:id{a-[^/]+}",
            "/v1/models/:model{[^/]+:generateContent}",
            "/v1/models/:model{[^/]+:streamGenerateContent}",
            "/files/:name{[^/]+\\.json}");
  }

  @Test
  void mixedSegment_routeLineQuotesTheRegexForTypeScript() {
    var model =
        model(List.of(operation("json", "/files/{name}.json", null, responses())), Map.of());
    assertThat(source(generate(model), "src/routes.ts"))
        .contains(
            "  app.on(\"GET\", \"/files/:name{[^/]+\\\\.json}\", (c) => respond(c, \"json\"));");
  }

  @Test
  void mixedSegmentWithSuffixVerb_isRegisteredBeforeBareParam() {
    var bare = operation("get", "/x/{a}", null, responses());
    var verb = operation("act", "/x/{a}:verb", null, responses());
    assertThat(pathsOf(model(List.of(bare, verb), Map.of())))
        .containsExactly("/x/:a{[^/]+:verb}", "/x/:a");
  }

  @Test
  void deeperLiteralSegment_isRegisteredBeforeDeeperParam() {
    var first = operation("x", "/a/{x}/b", null, responses());
    var second = operation("y", "/a/c/{y}", null, responses());
    assertThat(pathsOf(model(List.of(first, second), Map.of())))
        .containsExactly("/a/c/:y", "/a/:x/b");
  }

  @Test
  void shorterRouteIsRegisteredFirstOnACommonPrefix() {
    var longer = operation("deep", "/a/{x}/b", null, responses());
    var shorter = operation("shallow", "/a/{x}", null, responses());
    assertThat(pathsOf(model(List.of(longer, shorter), Map.of())))
        .containsExactly("/a/:x", "/a/:x/b");
  }

  @Test
  void routesWithEqualKeysKeepModelOrder() {
    var q = operation("q", "/q/{b}", null, responses());
    var p = operation("p", "/p/{a}", null, responses());
    assertThat(pathsOf(model(List.of(q, p), Map.of()))).containsExactly("/q/:b", "/p/:a");
  }

  @Test
  void specialCharactersInIdsAndPaths_areEscapedAsLiterals() {
    List<String> lines = routeLines(generate(FixtureSpecs.load("reserved-words")));
    assertThat(lines).isNotEmpty().allMatch(line -> ROUTE_LINE.matcher(line).matches());

    var quoted = operation("say\"hi", "/q\"x", null, responses());
    String routes = source(generate(model(List.of(quoted), Map.of())), "src/routes.ts");
    assertThat(routes)
        .contains("  app.on(\"GET\", \"/q\\\"x\", (c) => respond(c, \"say\\\"hi\"));");
  }

  @Test
  void packageJson_pinsEveryDependencyExactly() {
    String json = source(generate(FixtureSpecs.load("petstore")), "package.json");
    assertThat(json)
        .doesNotContain("^")
        .doesNotContain("~")
        .doesNotContain("latest")
        .doesNotContain("*")
        .contains("\"hono\": \"4.6.14\"")
        .contains("\"@hono/node-server\": \"1.13.7\"")
        .contains("\"ajv\": \"8.17.1\"")
        .contains("\"ajv-formats\": \"3.0.1\"")
        .contains("\"typescript\": \"5.9.3\"")
        .contains("\"@types/node\": \"20.19.43\"");
  }

  @Test
  void packageJson_scopedNameRendersTheScopedPackageName() {
    var scoped = ctx(new PackageNames("acme", "petstore", null, null, null));
    assertThat(source(generator.generate(FixtureSpecs.load("petstore"), scoped), "package.json"))
        .contains("\"name\": \"@acme/petstore-mock\",");
  }

  @Test
  void tsconfig_resolvesJsonModules() {
    assertThat(source(generate(FixtureSpecs.load("petstore")), "tsconfig.json"))
        .contains("\"resolveJsonModule\": true")
        .contains("\"module\": \"NodeNext\"")
        .contains("\"moduleResolution\": \"NodeNext\"");
  }

  @Test
  void serverTs_exitsOnSigintAndSigterm() {
    assertThat(source(generate(FixtureSpecs.load("petstore")), "src/server.ts"))
        .contains(
            "for (const signal of [\"SIGINT\", \"SIGTERM\"] as const) process.on(signal, () => process.exit(0));");
  }

  @Test
  void dockerfile_installsDependenciesBeforeCopyingSource() {
    String dockerfile = source(generate(FixtureSpecs.load("petstore")), "Dockerfile");
    int copyManifest = dockerfile.indexOf("COPY package.json tsconfig.json ./");
    int install = dockerfile.indexOf("RUN npm install");
    int copySource = dockerfile.indexOf("COPY src ./src");
    assertThat(copyManifest).isNotNegative();
    assertThat(install).isGreaterThan(copyManifest);
    assertThat(copySource).isGreaterThan(install);
    assertThat(dockerfile.indexOf("RUN npm run build")).isGreaterThan(copySource);
  }

  @Test
  void readme_routeTableEscapesPipesAndBackticks() {
    var pipes = operation("op|id", "/a|b/{x}", null, responses());
    var ticks = operation("op`x", "/c/{y}", null, responses());
    String readme = source(generate(model(List.of(pipes, ticks), Map.of())), "README.md");
    assertThat(readme)
        .contains("| GET | `/a\\|b/:x` | `op\\|id` |")
        .contains("| GET | `/c/:y` | op\\`x |");
  }

  private List<GeneratedFile> generate(ApiModel model) {
    return generator.generate(model, ctx());
  }

  private static String source(List<GeneratedFile> files, String relative) {
    String path = ".emitkit/mock/" + relative;
    return files.stream()
        .filter(f -> f.path().equals(path))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no generated file " + path))
        .content();
  }

  private JsonNode examplesOf(ApiModel model) {
    return JSON.readTree(source(generate(model), "src/examples.json"));
  }

  private JsonNode schemasOf(ApiModel model) {
    return JSON.readTree(source(generate(model), "src/schemas.json"));
  }

  private static List<String> fieldNames(JsonNode object) {
    List<String> names = new ArrayList<>();
    object.propertyNames().forEach(names::add);
    return names;
  }

  private static List<String> pathsOf(ApiModel model) {
    return MockRoutes.of(model).stream().map(MockRoutes.Route::path).toList();
  }

  private static List<String> routeLines(List<GeneratedFile> files) {
    return source(files, "src/routes.ts").lines().filter(l -> l.startsWith(ROUTE_PREFIX)).toList();
  }

  private static GeneratorContext ctx() {
    return ctx(new PackageNames(null, "petstore", null, null, null));
  }

  private static GeneratorContext ctx(PackageNames names) {
    return new GeneratorContext(".emitkit/", "1.2.3", names, List.of(), Optional.empty());
  }

  /** One POST operation named {@code save} whose request body has the given content type. */
  private static ApiModel bodyModel(String contentType) {
    var body = new RequestBody(true, contentType, stringSchema());
    return model(List.of(saveOperation(body)), Map.of());
  }

  /** One POST operation named {@code save} with a required JSON body of the given schema. */
  private static Operation bodyOperation(Schema schema) {
    return saveOperation(new RequestBody(true, "application/json", schema));
  }

  private static Operation saveOperation(RequestBody body) {
    return new Operation(
        "save",
        false,
        "POST",
        "/save",
        "default",
        null,
        null,
        List.of(),
        body,
        responses(),
        List.of(),
        false);
  }

  private static ApiModel model(List<Operation> operations, Map<String, Schema> schemas) {
    return new ApiModel(
        new Info("Test", "1.0.0", null, null), List.of(), Map.of(), List.of(), operations, schemas);
  }

  private static Operation operation(
      String operationId, String path, RequestBody body, Map<String, Response> responses) {
    return new Operation(
        operationId,
        false,
        "GET",
        path,
        "default",
        null,
        null,
        List.of(),
        body,
        responses,
        List.of(),
        false);
  }

  private static Map<String, Response> responses(Response... responses) {
    Map<String, Response> out = new LinkedHashMap<>();
    for (Response response : responses) {
      out.put(response.status(), response);
    }
    return out;
  }

  private static Response response(String status, Schema schema, Object example) {
    return new Response(status, null, schema, example);
  }

  private static PrimitiveSchema stringSchema() {
    return new PrimitiveSchema(PrimitiveType.STRING, null, false, null);
  }
}
