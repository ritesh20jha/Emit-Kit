package dev.emitkit.gen.typescriptsdk;

import static java.util.stream.Collectors.joining;
import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.GeneratorOptions;
import dev.emitkit.gen.core.PackageNames;
import dev.emitkit.gen.core.TestPaths;
import dev.emitkit.gen.core.fixtures.FixtureSpecs;
import dev.emitkit.gen.core.golden.GoldenFiles;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.parse.SpecParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TypescriptSdkTestsTest {

  private static final String ROOT = ".emitkit/sdk/typescript/";
  private static final Pattern CALL = Pattern.compile("client\\.(\\w+)\\.(\\w+)\\(");
  private static final Pattern TITLE =
      Pattern.compile("^\\w+ sends method, path, query, headers and body$");

  private final TypeScriptSdkGenerator generator = new TypeScriptSdkGenerator();

  @ParameterizedTest
  @ValueSource(
      strings = {"petstore", "auth-schemes", "pagination", "multi-tag", "bookshelf", "params"})
  void testsMatchGolden(String fixture) {
    GoldenFiles.assertMatches(
        Path.of("src/test/resources/golden/with-tests/" + fixture),
        testFiles(FixtureSpecs.load(fixture)));
  }

  @Test
  void everyOperationHasOneTest() {
    var model = FixtureSpecs.load("petstore");
    long tests = testSource(model).lines().filter(line -> line.startsWith("  it(\"")).count();
    assertThat(tests).isEqualTo(model.operations().size());
  }

  @Test
  void testNamesFollowTheResourceMethodNames() {
    for (String fixture : List.of("multi-tag", "reserved-words")) {
      var files = generate(FixtureSpecs.load(fixture), true);
      assertThat(files).anyMatch(f -> f.path().contains("/test/"));
      for (GeneratedFile file : files) {
        if (!file.path().contains("/test/") || file.path().endsWith("fake-transport.ts")) {
          continue;
        }
        String resource =
            file.path().replace("/test/", "/src/resources/").replace(".test.ts", ".ts");
        String source = byPath(files, resource);
        Matcher call = CALL.matcher(file.content());
        while (call.find()) {
          assertThat(content(files, "src/client.ts")).contains("readonly " + call.group(1) + ":");
          assertThat(source).contains("  async " + call.group(2) + "(");
        }
      }
    }
  }

  @Test
  void renamedParamKeysAreUsedInTheCall() {
    var files = generate(localSpec("security-alternatives"), true);
    assertThat(content(files, "test/items.test.ts")).contains("headerLimit: 1");
  }

  @Test
  void testNamesStateTheCheck() {
    var titles =
        testSource(FixtureSpecs.load("petstore"))
            .lines()
            .filter(l -> l.startsWith("  it(\""))
            .toList();
    assertThat(titles).isNotEmpty();
    for (String line : titles) {
      String title = line.substring("  it(\"".length(), line.indexOf("\", async"));
      assertThat(TITLE.matcher(title).matches()).as(title).isTrue();
    }
  }

  @Test
  void buildTsconfigDoesNotIncludeTests() {
    assertThat(content(generate(FixtureSpecs.load("petstore"), true), "tsconfig.json"))
        .isEqualTo(read("src/test/resources/golden/petstore/" + ROOT + "tsconfig.json"));
  }

  @Test
  void packageJsonGetsTestScriptAndVitest() {
    assertThat(content(generate(FixtureSpecs.load("petstore"), true), "package.json"))
        .contains("\"test\": \"vitest run\"")
        .contains("\"vitest\": \"" + TsTests.VITEST_VERSION + "\"");
  }

  @Test
  void testsOffEmitsNoTestFilesAndV1PackageJson() {
    var files = generator.generate(FixtureSpecs.load("petstore"), ctx(false));
    assertThat(files).noneMatch(f -> f.path().contains("/test/"));
    GoldenFiles.assertMatches("petstore", files);
  }

  @Test
  void defaultOptionsEmitNoTests() {
    var context =
        new GeneratorContext(
            ".emitkit/",
            "1.2.3",
            names("acme", "petstore-sdk"),
            List.of("typescript"),
            Optional.empty());
    assertThat(generator.generate(FixtureSpecs.load("petstore"), context))
        .noneMatch(f -> f.path().contains("/test/"));
  }

  @Test
  void testFilesAreRecognisedByTestPaths() {
    var tests =
        testFiles(FixtureSpecs.load("petstore")).stream()
            .filter(f -> f.path().contains("/test/"))
            .toList();
    assertThat(tests).isNotEmpty();
    for (GeneratedFile file : tests) {
      String relative = file.path().substring(".emitkit/".length());
      assertThat(TestPaths.isTestFile(relative)).as(relative).isTrue();
    }
  }

  @Test
  void aSpecWithNoOperationsEmitsNoTestFiles() {
    var files = generate(FixtureSpecs.load("no-operations"), true);
    assertThat(files)
        .noneMatch(f -> TestPaths.isTestFile(f.path().substring(".emitkit/".length())));
    assertThat(files).noneMatch(f -> f.path().contains("/test/"));
    assertThat(content(files, "src/client.ts")).isNotEmpty();
  }

  /** The generated test files and package.json of {@code model}, with tests on. */
  private List<GeneratedFile> testFiles(ApiModel model) {
    return generate(model, true).stream()
        .filter(f -> f.path().contains("/test/") || f.path().endsWith("package.json"))
        .toList();
  }

  /** The text of every generated test file of {@code model}, joined. */
  private String testSource(ApiModel model) {
    return generate(model, true).stream()
        .filter(f -> f.path().contains("/test/"))
        .map(GeneratedFile::content)
        .collect(joining());
  }

  private List<GeneratedFile> generate(ApiModel model, boolean generateTests) {
    return generator.generate(model, ctx(generateTests));
  }

  /** The content of the file at {@code relative} under the SDK root. */
  private static String content(List<GeneratedFile> files, String relative) {
    return byPath(files, ROOT + relative);
  }

  private static String byPath(List<GeneratedFile> files, String path) {
    return files.stream()
        .filter(f -> f.path().equals(path))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no generated file " + path))
        .content();
  }

  private static GeneratorContext ctx(boolean generateTests) {
    return new GeneratorContext(
            ".emitkit/",
            "1.2.3",
            names("acme", "petstore-sdk"),
            List.of("typescript"),
            Optional.empty())
        .withOptions(new GeneratorOptions(null, generateTests));
  }

  private static PackageNames names(String scope, String npmName) {
    return new PackageNames(scope, npmName, "petstore", "dev.acme", "petstore");
  }

  private static ApiModel localSpec(String name) {
    try (InputStream in =
        TypescriptSdkTestsTest.class.getResourceAsStream("/specs/" + name + ".yaml")) {
      String raw = new String(in.readAllBytes(), StandardCharsets.UTF_8);
      return new SpecParser().parse(raw).model();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String read(String path) {
    try {
      return Files.readString(Path.of(path), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
