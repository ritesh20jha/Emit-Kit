package dev.emitkit.gen.docssite;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.gen.core.DocsAiAssistant;
import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.GeneratorId;
import dev.emitkit.gen.core.GeneratorOptions;
import dev.emitkit.gen.core.PackageNames;
import dev.emitkit.gen.core.fixtures.FixtureSpecs;
import dev.emitkit.gen.core.golden.GoldenFiles;
import dev.emitkit.gen.docs.DocsGenerator;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.EnumSchema;
import dev.emitkit.spec.model.Info;
import dev.emitkit.spec.model.Operation;
import dev.emitkit.spec.model.ParamLocation;
import dev.emitkit.spec.model.Parameter;
import dev.emitkit.spec.model.PrimitiveSchema;
import dev.emitkit.spec.model.PrimitiveType;
import dev.emitkit.spec.model.RefSchema;
import dev.emitkit.spec.model.RequestBody;
import dev.emitkit.spec.model.Response;
import dev.emitkit.spec.model.Schema;
import dev.emitkit.spec.model.Server;
import dev.emitkit.spec.model.Tag;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class DocsSiteGeneratorTest {

  private static final String OPENAPI = ".emitkit/docs-site/openapi.json";
  private static final String PAGES = ".emitkit/docs-site/docs/";
  private static final String INDEX = ".emitkit/docs-site/index.html";
  private static final String WORKFLOW = ".github/workflows/emitkit-docs-pages.yml";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final DocsSiteGenerator generator = new DocsSiteGenerator();

  @ParameterizedTest
  @ValueSource(strings = {"petstore", "auth-schemes", "multi-tag"})
  void goldenOutput_matches(String fixture) {
    GoldenFiles.assertMatches(
        fixture, generator.generate(FixtureSpecs.load(fixture), ctx(".emitkit/", "/emitkit/")));
  }

  @Test
  void idIsDOCS_SITE() {
    assertThat(generator.id()).isEqualTo(GeneratorId.DOCS_SITE);
  }

  @Test
  void openApiDocument_hasRequiredTopLevelKeys() {
    JsonNode doc = openApi(FixtureSpecs.load("petstore"));
    assertThat(doc.propertyNames()).contains("openapi", "info", "paths", "components");
    assertThat(doc.get("openapi").asString()).isEqualTo("3.1.0");
    assertThat(doc.get("info").get("title").asString()).isEqualTo("Petstore");
    assertThat(doc.get("info").get("version").asString()).isEqualTo("1.2.3");
  }

  @Test
  void openApiDocument_pathsMatchModelOperations() {
    JsonNode paths = openApi(FixtureSpecs.load("petstore")).get("paths");
    assertThat(paths.propertyNames()).containsExactly("/pets", "/pets/{petId}");
    assertThat(paths.get("/pets").propertyNames()).containsExactly("get", "post");
    assertThat(paths.get("/pets").get("post").get("operationId").asString()).isEqualTo("createPet");
    assertThat(paths.get("/pets/{petId}").get("get").get("operationId").asString())
        .isEqualTo("getPetById");
  }

  @Test
  void openApiDocument_operationsCarryOperationIdAndTags() {
    ApiModel model = FixtureSpecs.load("multi-tag");
    JsonNode paths = openApi(model).get("paths");
    for (Operation op : model.operations()) {
      JsonNode node = paths.get(op.path()).get(op.method().toLowerCase(Locale.ROOT));
      assertThat(node.get("operationId").asString()).isEqualTo(op.operationId());
      assertThat(node.get("tags").get(0).asString()).isEqualTo(op.tag());
    }
  }

  @Test
  void openApiDocument_topLevelRefStaysAReference() {
    JsonNode schema =
        openApi(FixtureSpecs.load("petstore"))
            .get("paths")
            .get("/pets/{petId}")
            .get("get")
            .get("responses")
            .get("200")
            .get("content")
            .get("application/json")
            .get("schema");
    assertThat(schema).isEqualTo(JSON.readTree("{\"$ref\": \"#/components/schemas/Pet\"}"));
  }

  @Test
  void openApiDocument_nestedRefsStayReferences() {
    JsonNode schema =
        openApi(FixtureSpecs.load("petstore"))
            .get("paths")
            .get("/pets")
            .get("get")
            .get("responses")
            .get("200")
            .get("content")
            .get("application/json")
            .get("schema");
    assertThat(schema)
        .isEqualTo(
            JSON.readTree(
                "{\"type\": \"array\", \"items\": {\"$ref\": \"#/components/schemas/Pet\"}}"));
  }

  @Test
  void openApiDocument_keepsInfoDescriptionContactAndTags() {
    ApiModel base = FixtureSpecs.load("petstore");
    ApiModel model =
        new ApiModel(
            new Info("Petstore", "1.0.0", "The pet API.", "pets@example.com"),
            base.servers(),
            base.securitySchemes(),
            List.of(new Tag("pets", "Pet operations"), new Tag("store", null)),
            base.operations(),
            base.schemas());

    JsonNode doc = openApi(model);
    assertThat(doc.propertyNames())
        .containsExactly("openapi", "info", "servers", "tags", "paths", "components");
    assertThat(doc.get("info"))
        .isEqualTo(
            JSON.readTree(
                "{\"title\": \"Petstore\", \"version\": \"1.2.3\", "
                    + "\"description\": \"The pet API.\", "
                    + "\"contact\": {\"email\": \"pets@example.com\"}}"));
    assertThat(doc.get("tags"))
        .isEqualTo(
            JSON.readTree(
                "[{\"name\": \"pets\", \"description\": \"Pet operations\"}, {\"name\": \"store\"}]"));
  }

  @Test
  void openApiDocument_optionalFieldsAppearOnlyWhenSet() {
    ApiModel base = FixtureSpecs.load("petstore");
    ApiModel model =
        new ApiModel(
            base.info(),
            List.of(new Server("/", "Production"), new Server("/staging", null)),
            base.securitySchemes(),
            base.tags(),
            base.operations(),
            base.schemas());
    model = withOperation(model, "listPets", DocsSiteGeneratorTest::deprecated);
    model =
        withOperation(
            model,
            "getPetById",
            op ->
                copy(
                    op,
                    op.parameters(),
                    Map.of("200", new Response("200", null, null)),
                    op.securityRequirements()));

    JsonNode doc = openApi(model);
    assertThat(doc.get("servers").get(0).get("description").asString()).isEqualTo("Production");
    assertThat(doc.get("servers").get(1).has("description")).isFalse();
    assertThat(doc.get("paths").get("/pets").get("get").get("deprecated").asBoolean()).isTrue();
    assertThat(doc.get("paths").get("/pets").get("post").has("deprecated")).isFalse();
    assertThat(doc.get("paths").get("/pets/{petId}").get("get").has("deprecated")).isFalse();
    assertThat(
            doc.get("paths")
                .get("/pets/{petId}")
                .get("get")
                .get("responses")
                .get("200")
                .get("description")
                .asString())
        .isEmpty();
  }

  @Test
  void openApiDocument_refNamesAreJsonPointerEscaped() {
    ApiModel base = FixtureSpecs.load("petstore");
    Map<String, Schema> schemas = new LinkedHashMap<>(base.schemas());
    schemas.put("a/b~c", new PrimitiveSchema(PrimitiveType.STRING, null, false, null));
    ApiModel model =
        withOperation(
            withSchemas(base, schemas),
            "getPetById",
            op ->
                withResponse(
                    op, "200", new Response("200", "ok", new RefSchema("a/b~c", false, null))));

    JsonNode doc = openApi(model);
    assertThat(doc.get("components").get("schemas").has("a/b~c")).isTrue();
    JsonNode ref =
        doc.get("paths")
            .get("/pets/{petId}")
            .get("get")
            .get("responses")
            .get("200")
            .get("content")
            .get("application/json")
            .get("schema");
    assertThat(ref.get("$ref").asString()).isEqualTo("#/components/schemas/a~1b~0c");
  }

  @Test
  void openApiDocument_embedsExamples() {
    JsonNode createPet =
        openApi(FixtureSpecs.load("petstore")).get("paths").get("/pets").get("post");
    assertThat(createPet.get("requestBody").get("content").get("application/json").get("example"))
        .isEqualTo(JSON.readTree("{\"id\": 1, \"name\": \"string\", \"tag\": \"string\"}"));
  }

  @Test
  void openApiDocument_specExampleOverridesSynthesizedParameterExample() {
    ApiModel base = FixtureSpecs.load("petstore");
    Parameter limit = op(base, "listPets").parameters().getFirst();
    Parameter withExample =
        new Parameter(
            limit.name(), limit.in(), limit.required(), limit.schema(), limit.description(), 25);
    ApiModel model =
        withOperation(
            base,
            "listPets",
            op -> copy(op, List.of(withExample), op.responses(), op.securityRequirements()));

    JsonNode parameter =
        openApi(model).get("paths").get("/pets").get("get").get("parameters").get(0);
    assertThat(parameter.get("example").asInt()).isEqualTo(25);
  }

  @Test
  void openApiDocument_nullExamplesAreOmitted() {
    // An enum with no values synthesizes null, so no example key may be written.
    Schema empty = new EnumSchema(PrimitiveType.STRING, List.of(), false, null);
    ApiModel base = FixtureSpecs.load("petstore");
    ApiModel model =
        withOperation(
            base,
            "getPetById",
            op ->
                copy(
                    op,
                    List.of(new Parameter("petId", ParamLocation.PATH, true, empty, null)),
                    Map.of("200", new Response("200", "ok", empty)),
                    op.securityRequirements()));
    model =
        withOperation(
            model,
            "createPet",
            op ->
                copy(
                    op,
                    op.parameters(),
                    op.responses(),
                    op.securityRequirements(),
                    new RequestBody(true, "application/json", empty)));

    JsonNode doc = openApi(model);
    JsonNode get = doc.get("paths").get("/pets/{petId}").get("get");
    assertThat(get.get("parameters").get(0).has("example")).isFalse();
    assertThat(
            get.get("responses").get("200").get("content").get("application/json").has("example"))
        .isFalse();
    JsonNode post = doc.get("paths").get("/pets").get("post");
    assertThat(post.get("requestBody").get("content").get("application/json").has("example"))
        .isFalse();
  }

  @Test
  void openApiDocument_securitySchemesAreMapped() {
    JsonNode schemes = openApi(FixtureSpecs.load("auth-schemes")).get("components");
    JsonNode securitySchemes = schemes.get("securitySchemes");
    assertThat(securitySchemes.get("headerKey"))
        .isEqualTo(
            JSON.readTree("{\"type\": \"apiKey\", \"in\": \"header\", \"name\": \"X-API-Key\"}"));
    assertThat(securitySchemes.get("queryKey"))
        .isEqualTo(
            JSON.readTree("{\"type\": \"apiKey\", \"in\": \"query\", \"name\": \"api_key\"}"));
    assertThat(securitySchemes.get("bearerAuth"))
        .isEqualTo(JSON.readTree("{\"type\": \"http\", \"scheme\": \"bearer\"}"));
    assertThat(securitySchemes.get("basicAuth"))
        .isEqualTo(JSON.readTree("{\"type\": \"http\", \"scheme\": \"basic\"}"));
    // The model keeps no flows, so OAuth2 is written as a bearer token.
    assertThat(securitySchemes.get("oauth"))
        .isEqualTo(JSON.readTree("{\"type\": \"http\", \"scheme\": \"bearer\"}"));
  }

  @Test
  void openApiDocument_securityRequirementsPerOperation() {
    JsonNode paths = openApi(FixtureSpecs.load("auth-schemes")).get("paths");
    assertThat(paths.get("/header-key").get("get").get("security"))
        .isEqualTo(JSON.readTree("[{\"headerKey\": []}]"));
    assertThat(paths.get("/inherited").get("get").get("security"))
        .isEqualTo(JSON.readTree("[{\"bearerAuth\": []}]"));
    // An operation that declares no requirements at all omits the key.
    assertThat(paths.get("/public").get("get").has("security")).isFalse();
  }

  @Test
  void openApiDocument_emptyAlternativeIsAnEmptyObject() {
    ApiModel base = FixtureSpecs.load("auth-schemes");
    ApiModel model =
        withOperation(
            base,
            "getWithHeaderKey",
            op ->
                copy(
                    op, op.parameters(), op.responses(), List.of(List.of(), List.of("headerKey"))));

    JsonNode security = openApi(model).get("paths").get("/header-key").get("get").get("security");
    assertThat(security).isEqualTo(JSON.readTree("[{}, {\"headerKey\": []}]"));
  }

  @Test
  void openApiDocument_isByteStable() {
    ApiModel model = FixtureSpecs.load("petstore");
    assertThat(generator.generate(model, ctx(".emitkit/", "/")))
        .isEqualTo(generator.generate(model, ctx(".emitkit/", "/")));
  }

  @Test
  void outputDirTrailingSlashesAreNormalised() {
    List<GeneratedFile> files =
        generator.generate(FixtureSpecs.load("petstore"), ctx(".emitkit//", "/"));
    assertThat(files).extracting(GeneratedFile::path).contains(OPENAPI, PAGES + "index.html");
  }

  @Test
  void basePath_nullOrBlank_isSlash() {
    assertThat(DocsSiteGenerator.base(null)).isEqualTo("/");
    assertThat(DocsSiteGenerator.base("  ")).isEqualTo("/");
  }

  @Test
  void basePath_isNormalised() {
    assertThat(DocsSiteGenerator.base("emitkit")).isEqualTo("/emitkit/");
    assertThat(DocsSiteGenerator.base("/a/b//")).isEqualTo("/a/b/");
    assertThat(DocsSiteGenerator.base("/")).isEqualTo("/");
  }

  @Test
  void everyDocsMarkdownFile_becomesAnHtmlPage() {
    ApiModel model = FixtureSpecs.load("multi-tag");
    List<String> expected =
        new DocsGenerator()
            .generate(model, ctx(".emitkit/", "/")).stream()
                .map(file -> PAGES + stem(file.path()) + ".html")
                .toList();
    List<String> pages =
        generator.generate(model, ctx(".emitkit/", "/")).stream()
            .map(GeneratedFile::path)
            .filter(path -> path.startsWith(PAGES))
            .toList();
    assertThat(pages).containsExactlyElementsOf(expected);
  }

  @Test
  void rawHtmlInDescriptionIsEscaped() {
    ApiModel model = withDescription(FixtureSpecs.load("petstore"), "<script>alert(1)</script>");
    assertThat(pageHtml(model, "pets"))
        .contains("&lt;script&gt;alert(1)&lt;/script&gt;")
        .doesNotContain("<script>");
  }

  @Test
  void javascriptLinkInDescriptionIsNeutralised() {
    ApiModel model = withDescription(FixtureSpecs.load("petstore"), "[x](javascript:alert(1))");
    assertThat(pageHtml(model, "pets"))
        .contains("<a rel=\"nofollow\" href=\"\">x</a>")
        .doesNotContain("javascript:");
  }

  @Test
  void markdownLinksBetweenPages_pointToHtml() {
    ApiModel model = FixtureSpecs.load("petstore");
    assertThat(pageHtml(model, "index")).contains("href=\"/emitkit/docs/pets.html\"");
    assertThat(pageHtml(model, "pets")).contains("href=\"/emitkit/docs/index.html\"");
  }

  @Test
  void pageNav_listsEveryPage() {
    List<GeneratedFile> files =
        generator.generate(FixtureSpecs.load("multi-tag"), ctx(".emitkit/", "/emitkit/"));
    List<String> pages =
        files.stream().map(GeneratedFile::path).filter(path -> path.startsWith(PAGES)).toList();
    assertThat(pages).hasSizeGreaterThan(1);
    for (String page : pages) {
      String html = pageHtml(files, page);
      for (String target : pages) {
        assertThat(html)
            .contains("href=\"/emitkit/docs/" + target.substring(PAGES.length()) + "\"");
      }
    }
  }

  @Test
  void apiTitleWithMarkup_isEscapedInTheHead() {
    ApiModel model = withTitle(FixtureSpecs.load("petstore"), "<img src=x onerror=1>");
    assertThat(pageHtml(model, "index"))
        .contains("<title>&lt;img src=x onerror=1&gt;</title>")
        .doesNotContain("<img");
  }

  @Test
  void generatorDoesNotCallTheAiAssistant() {
    var calls = new AtomicInteger();
    DocsAiAssistant assistant =
        (tag, ops) -> {
          calls.incrementAndGet();
          throw new IllegalStateException("the docs site must not ask the assistant");
        };
    ApiModel model = FixtureSpecs.load("petstore");
    assertThat(generator.generate(model, ctx(".emitkit/", "/emitkit/", Optional.of(assistant))))
        .isEqualTo(generator.generate(model, ctx(".emitkit/", "/emitkit/")));
    assertThat(calls).hasValue(0);
  }

  @Test
  void indexHtml_loadsPinnedScalarFromJsDelivr() {
    String index =
        pageHtml(generator.generate(FixtureSpecs.load("petstore"), ctx(".emitkit/", "/")), INDEX);
    assertThat(index)
        .contains(
            "<script src=\"https://cdn.jsdelivr.net/npm/@scalar/api-reference@1.87.0/dist/browser/standalone.js\"></script>")
        .doesNotContain("latest");
  }

  @Test
  void indexHtml_dataUrlUsesBasePath() {
    String index =
        pageHtml(
            generator.generate(FixtureSpecs.load("petstore"), ctx(".emitkit/", "/emitkit/")),
            INDEX);
    assertThat(index).contains("data-url=\"/emitkit/openapi.json\"");
  }

  @Test
  void pagesWorkflow_isAtTheRepoRoot() {
    List<String> workflows =
        generator.generate(FixtureSpecs.load("petstore"), ctx(".emitkit/", "/")).stream()
            .map(GeneratedFile::path)
            .filter(path -> path.endsWith("emitkit-docs-pages.yml"))
            .toList();
    assertThat(workflows).containsExactly(WORKFLOW);
  }

  @Test
  void pagesWorkflow_triggersOnSdkTags() {
    assertThat(workflow(".emitkit/")).contains("on:\n  push:\n    tags:\n      - 'sdk/v*'\n");
  }

  @Test
  void pagesWorkflow_uploadPathFollowsOutputDir() {
    assertThat(workflow(".emitkit/")).contains("path: \".emitkit/docs-site\"");
    assertThat(workflow("")).contains("path: \"docs-site\"");
  }

  @Test
  void pagesWorkflow_actionsPinnedBySha() {
    List<String> uses =
        workflow(".emitkit/").lines().filter(line -> line.contains("uses:")).toList();
    assertThat(uses).hasSize(4);
    assertThat(uses)
        .allMatch(
            line -> line.matches(".*uses: actions/[a-z-]+@[0-9a-f]{40} # v\\d+\\.\\d+\\.\\d+$"));
  }

  @Test
  void pagesWorkflow_uploadPathIsYamlQuoted() {
    // A backslash cannot reach here: GeneratedFile rejects a backslash in every path.
    assertThat(workflow("a\"b/")).contains("path: \"a\\\"b/docs-site\"\n");
  }

  @Test
  void pagesWorkflow_explainsTheOneTimeSetup() {
    assertThat(workflow(".emitkit/"))
        .contains("Source: GitHub Actions")
        .contains("add a tag rule for sdk/v*");
  }

  @Test
  void pagesWorkflow_keepsGithubExpressionsLiteral() {
    assertThat(workflow(".emitkit/")).contains("${{ steps.deployment.outputs.page_url }}");
  }

  private String workflow(String outputDir) {
    return pageHtml(
        generator.generate(FixtureSpecs.load("petstore"), ctx(outputDir, "/")), WORKFLOW);
  }

  private String pageHtml(ApiModel model, String stem) {
    return pageHtml(
        generator.generate(model, ctx(".emitkit/", "/emitkit/")), PAGES + stem + ".html");
  }

  private static String pageHtml(List<GeneratedFile> files, String path) {
    return files.stream()
        .filter(file -> file.path().equals(path))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no " + path + " in " + files))
        .content();
  }

  private static String stem(String path) {
    return path.substring(path.lastIndexOf('/') + 1).replace(".md", "");
  }

  private static ApiModel withDescription(ApiModel model, String description) {
    return withOperation(
        model,
        "listPets",
        op ->
            new Operation(
                op.operationId(),
                op.operationIdSynthesized(),
                op.method(),
                op.path(),
                op.tag(),
                op.summary(),
                description,
                op.parameters(),
                op.requestBody(),
                op.responses(),
                op.security(),
                op.deprecated(),
                op.securityRequirements()));
  }

  private static ApiModel withTitle(ApiModel model, String title) {
    Info info = model.info();
    return new ApiModel(
        new Info(title, info.version(), info.description(), info.contactEmail()),
        model.servers(),
        model.securitySchemes(),
        model.tags(),
        model.operations(),
        model.schemas());
  }

  private JsonNode openApi(ApiModel model) {
    List<GeneratedFile> files = generator.generate(model, ctx(".emitkit/", "/"));
    GeneratedFile openApi =
        files.stream()
            .filter(file -> file.path().equals(OPENAPI))
            .findFirst()
            .orElseThrow(() -> new AssertionError("no " + OPENAPI + " in " + files));
    return JSON.readTree(openApi.content());
  }

  private static GeneratorContext ctx(String outputDir, @Nullable String basePath) {
    return ctx(outputDir, basePath, Optional.empty());
  }

  private static GeneratorContext ctx(
      String outputDir, @Nullable String basePath, Optional<DocsAiAssistant> ai) {
    return new GeneratorContext(
            outputDir,
            "1.2.3",
            new PackageNames(null, "docs-site", null, null, null),
            List.of(),
            ai)
        .withOptions(new GeneratorOptions(basePath, false));
  }

  private static Operation op(ApiModel model, String operationId) {
    return model.operations().stream()
        .filter(op -> op.operationId().equals(operationId))
        .findFirst()
        .orElseThrow();
  }

  private static ApiModel withSchemas(ApiModel model, Map<String, Schema> schemas) {
    return new ApiModel(
        model.info(),
        model.servers(),
        model.securitySchemes(),
        model.tags(),
        model.operations(),
        schemas);
  }

  private static ApiModel withOperation(
      ApiModel model, String operationId, UnaryOperator<Operation> change) {
    List<Operation> operations =
        model.operations().stream()
            .map(op -> op.operationId().equals(operationId) ? change.apply(op) : op)
            .toList();
    return new ApiModel(
        model.info(),
        model.servers(),
        model.securitySchemes(),
        model.tags(),
        operations,
        model.schemas());
  }

  private static Operation deprecated(Operation op) {
    return new Operation(
        op.operationId(),
        op.operationIdSynthesized(),
        op.method(),
        op.path(),
        op.tag(),
        op.summary(),
        op.description(),
        op.parameters(),
        op.requestBody(),
        op.responses(),
        op.security(),
        true,
        op.securityRequirements());
  }

  private static Operation withResponse(Operation op, String status, Response response) {
    Map<String, Response> responses = new LinkedHashMap<>(op.responses());
    responses.put(status, response);
    return copy(op, op.parameters(), responses, op.securityRequirements());
  }

  /** A copy of {@code op} with the given parameters, responses and requirements. */
  private static Operation copy(
      Operation op,
      List<Parameter> parameters,
      Map<String, Response> responses,
      List<List<String>> requirements) {
    return copy(op, parameters, responses, requirements, op.requestBody());
  }

  /** A copy of {@code op} with the given parameters, responses, requirements and body. */
  private static Operation copy(
      Operation op,
      List<Parameter> parameters,
      Map<String, Response> responses,
      List<List<String>> requirements,
      @Nullable RequestBody body) {
    return new Operation(
        op.operationId(),
        op.operationIdSynthesized(),
        op.method(),
        op.path(),
        op.tag(),
        op.summary(),
        op.description(),
        parameters,
        body,
        responses,
        op.security(),
        op.deprecated(),
        requirements);
  }
}
