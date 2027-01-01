package dev.emitkit.gen.javasdk;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.GeneratorOptions;
import dev.emitkit.gen.core.PackageNames;
import dev.emitkit.gen.core.fixtures.FixtureSpecs;
import dev.emitkit.gen.core.golden.GoldenFiles;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.parse.SpecParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class JavaSdkTestsTest {

  private static final String TEST_ROOT = ".emitkit/sdk/java/src/test/java/com/acme/petssdk/";
  private static final String MAIN_ROOT = ".emitkit/sdk/java/src/main/java/com/acme/petssdk/";
  private static final String BUILD_FILE = ".emitkit/sdk/java/build.gradle.kts";
  private static final Pattern TEST_METHOD =
      Pattern.compile("^[a-z][A-Za-z0-9]*_sendsMethodPathQueryHeadersBody$");

  private final JavaSdkGenerator generator = new JavaSdkGenerator();

  @ParameterizedTest
  @ValueSource(
      strings = {
        "petstore",
        "auth-schemes",
        "polymorphism",
        "enums",
        "pagination",
        "no-operation-ids",
        "reserved-words",
        "deep-nesting",
        "multi-tag",
        "bookshelf"
      })
  void testsMatchGolden(String fixture) {
    GoldenFiles.assertMatches(
        Path.of("src/test/resources/golden/with-tests/" + fixture), testFiles(fixture));
  }

  @Test
  void everyOperationHasOneTestMethod() {
    long tests =
        testFiles("petstore").stream()
            .map(GeneratedFile::content)
            .mapToLong(content -> Pattern.compile("@Test").matcher(content).results().count())
            .sum();
    assertThat(tests).isEqualTo(FixtureSpecs.load("petstore").operations().size());
  }

  @Test
  void testMethodNamesStateTheCheck() {
    List<String> names =
        testFiles("petstore").stream()
            .filter(f -> f.path().endsWith("ApiTest.java"))
            .flatMap(f ->
                Pattern.compile("void (\\w+)\\(\\) throws Exception")
                    .matcher(f.content())
                    .results()
                    .map(m -> m.group(1)))
            .toList();
    assertThat(names).hasSize(3);
    assertThat(names).allMatch(name -> TEST_METHOD.matcher(name).matches());
  }

  @Test
  void callsUseTheResourceMethodNamesAndArgumentTypes() {
    String pets = content(testFiles("petstore"), TEST_ROOT + "PetsApiTest.java");
    assertThat(pets)
        .contains(
            """
            client.pets().listPets(ex("{\\"limit\\":1}", new TypeReference<PetsApi.ListPetsOptions>() {}));\
            """,
            """
            client.pets().createPet(ex("{\\"id\\":1,\\"name\\":\\"x\\"}", new TypeReference<Pet>() {}));\
            """,
            "client.pets().getPetById(ex(\"1\", new TypeReference<Long>() {}));");
  }

  @Test
  void multiTagAndPaginationCallsNameMethodsThatTheResourceDeclares() {
    for (String fixture : List.of("multi-tag", "pagination")) {
      List<GeneratedFile> files = generate(fixture, true);
      Pattern call = Pattern.compile("client\\.(\\w+)\\(\\)\\.(\\w+)\\(");
      for (GeneratedFile test :
          files.stream().filter(f -> f.path().contains("/src/test/")).toList()) {
        if (!test.path().endsWith("ApiTest.java")) {
          continue;
        }
        String resource = test.path().substring(test.path().lastIndexOf('/') + 1);
        resource = resource.replace("Test.java", ".java");
        String source = content(files, MAIN_ROOT + "resources/" + resource);
        var calls = call.matcher(test.content()).results().toList();
        assertThat(calls).as(fixture + " " + resource).isNotEmpty();
        for (var m : calls) {
          assertThat(Pattern.compile("public .* " + m.group(2) + "\\(").matcher(source).find())
              .as(fixture + " " + resource + " declares " + m.group(2))
              .isTrue();
        }
      }
    }
    String pagination = content(generate("pagination", true), TEST_ROOT + "DefaultApiTest.java");
    assertThat(pagination).contains("new TypeReference<DefaultApi.ListItemsOptions>() {}");
  }

  @Test
  void testsOffEmitsNoTestSourcesAndMatchesV1Golden() {
    List<GeneratedFile> files = generate("petstore", false);
    assertThat(files.stream().map(GeneratedFile::path)).noneMatch(p -> p.contains("/src/test/"));
    GoldenFiles.assertMatches("petstore", files);
  }

  @Test
  void fakeHttpClientImplementsEveryAbstractMethod() {
    String fake = content(testFiles("petstore"), TEST_ROOT + "FakeHttpClient.java");
    assertThat(fake).contains("sendAsync", "cookieHandler", "sslContext", "executor", "bodyOf(");
  }

  @Test
  void buildFileDeclaresJUnitWhenTestsOn() {
    String build = content(generate("petstore", true), BUILD_FILE);
    assertThat(build)
        .contains(
            "org.junit:junit-bom:" + JavaTests.JUNIT,
            "org.junit.jupiter:junit-jupiter\"",
            "org.junit.platform:junit-platform-launcher\"",
            "useJUnitPlatform()");
  }

  @Test
  void buildFileUnchangedWhenTestsOff() throws IOException {
    String v1 = Files.readString(Path.of("src/test/resources/golden/petstore/" + BUILD_FILE));
    assertThat(content(generate("petstore", false), BUILD_FILE)).isEqualTo(v1);
  }

  @Test
  void testFilesAreRecognisedByTestPaths() {
    // Stands in for TestPaths.isTestFile, which GEN-26 owns: every emitted test file lives under
    // the SDK's src/test/ tree.
    List<String> relative =
        generate("petstore", true).stream()
            .map(GeneratedFile::path)
            .filter(p -> p.contains("/src/test/"))
            .map(p -> p.substring(".emitkit/".length()))
            .toList();
    assertThat(relative).isNotEmpty();
    assertThat(relative).allMatch(p -> p.startsWith("sdk/java/src/test/"));
  }

  @Test
  void callPlanRecordsArgumentsInMethodOrderWithTheirKinds() {
    ApiModel model = FixtureSpecs.load("bookshelf");
    JavaTypeRenderer types = new JavaTypeRenderer(model, "com.acme.petssdk");
    JavaClientView view = JavaClientView.of(model, ctx(true));

    JavaResourceRenderer.Group books = group(model, "BooksApi");
    var createBook =
        call(JavaResourceRenderer.calls(books, types, view, model.securitySchemes()), "createBook");
    assertThat(createBook.args())
        .extracting(a -> a.javaType() + " " + a.kind() + " " + a.name())
        .containsExactly("String PARAM idempotencyKey", "BookInput BODY body");
    assertThat(createBook.args().get(0).param().name()).isEqualTo("Idempotency-Key");

    JavaResourceRenderer.Group authors = group(model, "AuthorsApi");
    var listAuthors =
        call(
            JavaResourceRenderer.calls(authors, types, view, model.securitySchemes()),
            "listAuthors");
    var options = listAuthors.args().get(0);
    assertThat(options.kind()).isEqualTo(JavaResourceRenderer.Arg.Kind.OPTIONS);
    assertThat(options.javaType()).isEqualTo("AuthorsApi.ListAuthorsOptions");
    assertThat(options.components())
        .extracting(a -> a.javaType() + " " + a.name())
        .containsExactly("AuthorsApi.ListAuthorsSort sort");

    JavaResourceRenderer.Group loans = group(model, "LoansApi");
    var createLoan =
        call(JavaResourceRenderer.calls(loans, types, view, model.securitySchemes()), "createLoan");
    assertThat(createLoan.args())
        .extracting(a -> a.javaType() + " " + a.kind() + " " + a.name())
        .containsExactly("LoanRequest BODY body", "LoansApi.CreateLoanOptions OPTIONS options");
    assertThat(createLoan.args().get(1).components())
        .extracting(a -> a.javaType() + " " + a.name())
        .containsExactly("String session");
  }

  @Test
  void aRequiredReferenceBackToItsOwnTypeLeavesThatPropertyOut() {
    // The SDK omits null fields, so the cyclic "parent" must not appear in the example body.
    var spec =
        """
        openapi: 3.0.3
        info: {title: Cycle, version: 1.0.0}
        paths:
          /nodes:
            post:
              operationId: createNode
              requestBody:
                required: true
                content:
                  application/json:
                    schema: {$ref: '#/components/schemas/Node'}
              responses: {'201': {description: created}}
        components:
          schemas:
            Node:
              type: object
              required: [id, parent]
              properties:
                id: {type: integer}
                parent: {$ref: '#/components/schemas/Node'}
        """;
    var result = new SpecParser().parse(spec);
    assertThat(result.errors()).isEmpty();
    String test =
        content(generator.generate(result.model(), ctx(true)), TEST_ROOT + "DefaultApiTest.java");
    assertThat(test)
        .contains("ex(\"{\\\"id\\\":1}\", new TypeReference<Node>() {})")
        .doesNotContain("parent");
  }

  @Test
  void aModelNamedLikeAFixedImportIsQualifiedAndNotImported() {
    // Test is a name the test file imports (org.junit.jupiter.api.Test) and uses for @Test.
    var spec =
        """
        openapi: 3.0.3
        info: {title: Clash, version: 1.0.0}
        paths:
          /tests:
            post:
              operationId: runTests
              parameters:
                - name: items
                  in: query
                  required: true
                  schema:
                    type: array
                    items: {$ref: '#/components/schemas/Test'}
              requestBody:
                required: true
                content:
                  application/json:
                    schema: {$ref: '#/components/schemas/Test'}
              responses: {'204': {description: done}}
        components:
          schemas:
            Test:
              type: object
              required: [id]
              properties:
                id: {type: integer}
        """;
    var result = new SpecParser().parse(spec);
    assertThat(result.errors()).isEmpty();
    String test =
        content(generator.generate(result.model(), ctx(true)), TEST_ROOT + "DefaultApiTest.java");
    assertThat(test)
        .contains(
            "new TypeReference<com.acme.petssdk.model.Test>() {}",
            "new TypeReference<List<com.acme.petssdk.model.Test>>() {}")
        .doesNotContain("import com.acme.petssdk.model.Test;");
  }

  @Test
  void importsNameOnlyTheTypesTheTestCodeUses() {
    // Genre and Color appear only inside an options record's JSON, never in the Java source.
    assertThat(content(testFiles("bookshelf"), TEST_ROOT + "BooksApiTest.java"))
        .doesNotContain("import com.acme.petssdk.model.Genre;");
    assertThat(content(testFiles("enums"), TEST_ROOT + "DefaultApiTest.java"))
        .doesNotContain("import com.acme.petssdk.model.Color;");
  }

  @Test
  void numberEnumsAreWrittenAsStringsInArgumentsAndAsNumbersOnTheWire() {
    // Jackson reads a number enum from a JSON string but not from a JSON number.
    var spec =
        """
        openapi: 3.0.3
        info: {title: Rates, version: 1.0.0}
        paths:
          /rates:
            post:
              operationId: setRate
              parameters:
                - name: rate
                  in: query
                  required: true
                  schema: {$ref: '#/components/schemas/Rate'}
              requestBody:
                required: true
                content:
                  application/json:
                    schema:
                      type: object
                      required: [level]
                      properties:
                        level: {type: number, enum: [1, 2.5]}
              responses: {'204': {description: done}}
        components:
          schemas:
            Rate:
              type: number
              enum: [1, 2.5]
        """;
    var result = new SpecParser().parse(spec);
    assertThat(result.errors()).isEmpty();
    String test =
        content(generator.generate(result.model(), ctx(true)), TEST_ROOT + "DefaultApiTest.java");
    assertThat(test)
        .contains(
            "ex(\"\\\"1.0\\\"\", new TypeReference<Rate>() {})",
            "\"{\\\"level\\\":\\\"1.0\\\"}\"",
            "MAPPER.readTree(\"{\\\"level\\\":1.0}\")",
            "\"&rate=1.0&\"");
  }

  @Test
  void percentEncodingMatchesUrlEncoderForUtf8() {
    // Expected values are what java.net.URLEncoder.encode(value, UTF_8) produces, with a space
    // written as %20 for segmentEncode. The inputs stay ASCII in the source.
    String[][] cases = {
      {"x", "x", "x"},
      {"a b", "a+b", "a%20b"},
      {"2024-01-01T00:00:00Z", "2024-01-01T00%3A00%3A00Z", "2024-01-01T00%3A00%3A00Z"},
      {"a,b", "a%2Cb", "a%2Cb"},
      {"~!*'()-._", "%7E%21*%27%28%29-._", "%7E%21*%27%28%29-._"},
      {"\u00e9\u20ac\uD83D\uDE00", "%C3%A9%E2%82%AC%F0%9F%98%80", "%C3%A9%E2%82%AC%F0%9F%98%80"},
      {"a+b&c=d/e?f#g%", "a%2Bb%26c%3Dd%2Fe%3Ff%23g%25", "a%2Bb%26c%3Dd%2Fe%3Ff%23g%25"},
      {"A-Z_az09", "A-Z_az09", "A-Z_az09"}
    };
    for (String[] c : cases) {
      assertThat(JavaTests.formEncode(c[0])).as("formEncode(" + c[0] + ")").isEqualTo(c[1]);
      assertThat(JavaTests.segmentEncode(c[0])).as("segmentEncode(" + c[0] + ")").isEqualTo(c[2]);
    }
  }

  private static JavaResourceRenderer.Group group(ApiModel model, String className) {
    return JavaResourceRenderer.groups(model).stream()
        .filter(g -> g.className().equals(className))
        .findFirst()
        .orElseThrow();
  }

  private static JavaResourceRenderer.Call call(
      List<JavaResourceRenderer.Call> calls, String method) {
    return calls.stream().filter(c -> c.method().equals(method)).findFirst().orElseThrow();
  }

  @Test
  void aSpecWithNoOperationsEmitsNoTestSources() {
    var files = generate("no-operations", true);
    assertThat(files).noneMatch(f -> f.path().contains("/src/test/"));
    assertThat(files).anyMatch(f -> f.path().contains("/src/main/java/"));
  }

  private List<GeneratedFile> testFiles(String fixture) {
    return generate(fixture, true).stream()
        .filter(
            f -> f.path().contains("/src/test/") || f.path().endsWith("/sdk/java/build.gradle.kts"))
        .toList();
  }

  private List<GeneratedFile> generate(String fixture, boolean generateTests) {
    return generator.generate(FixtureSpecs.load(fixture), ctx(generateTests));
  }

  private static String content(List<GeneratedFile> files, String path) {
    return files.stream().filter(f -> f.path().equals(path)).findFirst().orElseThrow().content();
  }

  private static GeneratorContext ctx(boolean generateTests) {
    return new GeneratorContext(
            ".emitkit/",
            "1.2.3",
            new PackageNames(null, "petstore-sdk", "petstore", "com.acme", "pets-sdk"),
            List.of("java"),
            Optional.empty())
        .withOptions(new GeneratorOptions(null, generateTests));
  }
}
