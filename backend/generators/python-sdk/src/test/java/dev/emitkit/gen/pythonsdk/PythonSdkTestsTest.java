package dev.emitkit.gen.pythonsdk;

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
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PythonSdkTestsTest {

  private static final String ROOT = ".emitkit/sdk/python/";

  private final PythonSdkGenerator generator = new PythonSdkGenerator();

  @ParameterizedTest
  @ValueSource(strings = {"petstore", "auth-schemes", "pagination", "multi-tag"})
  void testsMatchGolden(String fixture) {
    GoldenFiles.assertMatches(
        Path.of("src/test/resources/golden/with-tests/" + fixture),
        testFiles(FixtureSpecs.load(fixture)));
  }

  @Test
  void conftestDefinesFakeTransportWithoutNetwork() {
    var files = generate(FixtureSpecs.load("petstore"), true);
    assertThat(content(files, "tests/conftest.py"))
        .contains("httpx.MockTransport(")
        .contains("@pytest.fixture");
    for (GeneratedFile file : files) {
      if (file.path().contains("/tests/")) {
        assertThat(file.content()).as(file.path()).doesNotContain("httpx.Client()");
      }
    }
  }

  @Test
  void everyOperationHasOneTest() {
    var model = FixtureSpecs.load("petstore");
    long tests = testSource(model).lines().filter(line -> line.startsWith("def test_")).count();
    assertThat(tests).isEqualTo(model.operations().size());
  }

  @Test
  void responsesAreValidForReturnType() {
    assertThat(content(generate(FixtureSpecs.load("petstore"), true), "tests/test_pets.py"))
        .contains("text=\"[{\\\"id\\\":1,\\\"name\\\":\\\"x\\\"}]\"");
  }

  @Test
  void pyprojectGetsPytestExtraAndTestpaths() {
    assertThat(content(generate(FixtureSpecs.load("petstore"), true), "pyproject.toml"))
        .contains("test = [\"pytest==" + PyTests.PYTEST_VERSION + "\"]")
        .contains("testpaths = [\"tests\"]")
        .contains("pythonpath = [\".\"]");
  }

  @Test
  void testsOffEmitsNoTestFilesAndV1Pyproject() {
    var files = generator.generate(FixtureSpecs.load("petstore"), ctx(false));
    assertThat(files).noneMatch(f -> f.path().contains("/tests/"));
    GoldenFiles.assertMatches("petstore", files);
  }

  @Test
  void defaultOptionsEmitNoTests() {
    var context =
        new GeneratorContext(
            ".emitkit/", "1.2.3", names("acme-pets"), List.of("python"), Optional.empty());
    assertThat(generator.generate(FixtureSpecs.load("petstore"), context))
        .noneMatch(f -> f.path().contains("/tests/"));
  }

  @Test
  void testFilesAreRecognisedByTestPaths() {
    var tests =
        testFiles(FixtureSpecs.load("petstore")).stream()
            .filter(f -> f.path().contains("/tests/"))
            .toList();
    assertThat(tests).isNotEmpty();
    for (GeneratedFile file : tests) {
      String relative = file.path().substring(".emitkit/".length());
      assertThat(TestPaths.isTestFile(relative)).as(relative).isTrue();
    }
  }

  /** The generated test files and pyproject.toml of {@code model}, with tests on. */
  private List<GeneratedFile> testFiles(ApiModel model) {
    return generate(model, true).stream()
        .filter(f -> f.path().contains("/tests/") || f.path().endsWith("pyproject.toml"))
        .toList();
  }

  /** The text of every generated test module of {@code model}, joined. */
  private String testSource(ApiModel model) {
    return generate(model, true).stream()
        .filter(f -> f.path().contains("/tests/test_"))
        .map(GeneratedFile::content)
        .collect(joining("\n"));
  }

  private List<GeneratedFile> generate(ApiModel model, boolean generateTests) {
    return generator.generate(model, ctx(generateTests));
  }

  /** The content of the file at {@code relative} under the SDK root. */
  private static String content(List<GeneratedFile> files, String relative) {
    return files.stream()
        .filter(f -> f.path().equals(ROOT + relative))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no generated file " + relative))
        .content();
  }

  private static GeneratorContext ctx(boolean generateTests) {
    return new GeneratorContext(
            ".emitkit/", "1.2.3", names("acme-pets"), List.of("python"), Optional.empty())
        .withOptions(new GeneratorOptions(null, generateTests));
  }

  private static PackageNames names(String pypiName) {
    return new PackageNames(null, "petstore-sdk", pypiName, "dev.acme", "petstore");
  }
}
