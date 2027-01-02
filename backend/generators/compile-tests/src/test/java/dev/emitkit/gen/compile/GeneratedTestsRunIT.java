package dev.emitkit.gen.compile;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.gen.core.FileKind;
import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.Generator;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.GeneratorId;
import dev.emitkit.gen.core.GeneratorOptions;
import dev.emitkit.gen.core.PackageNames;
import dev.emitkit.gen.core.TestPaths;
import dev.emitkit.gen.core.fixtures.FixtureSpecs;
import dev.emitkit.gen.javasdk.JavaSdkGenerator;
import dev.emitkit.gen.pythonsdk.PythonSdkGenerator;
import dev.emitkit.gen.typescriptsdk.TypeScriptSdkGenerator;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.parse.ParseResult;
import dev.emitkit.spec.parse.SpecParser;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The generated SDK tests of every fixture run in the toolchain image: the check phase compiles
 * them, then the test phase runs vitest, pytest or the JUnit console over them, offline. A failing
 * test fails its report entry, so every entry must exit 0. Skips when the image is missing unless
 * {@code compile-tests.required} is true, in which case it fails.
 */
class GeneratedTestsRunIT {

  private static final String OUTPUT_DIR = ".emitkit/";
  private static final Path PYTHON_SDK_SPECS = Path.of("../python-sdk/src/test/resources/specs");
  private static final String PYTHON_ONLY_FIXTURE = "apikeys";

  private static final Map<GeneratorId, Subject> SUBJECTS =
      new EnumMap<>(
          Map.of(
              GeneratorId.TS_SDK, new Subject("typescript", "vitest", new TypeScriptSdkGenerator()),
              GeneratorId.PY_SDK, new Subject("python", "pytest", new PythonSdkGenerator()),
              GeneratorId.JAVA_SDK, new Subject("java", "junit", new JavaSdkGenerator())));

  private final ToolchainContainer toolchain = new ToolchainContainer();

  @BeforeAll
  static void requireToolchain() {
    ToolchainContainer.requireToolchainImage();
  }

  /** The fixtures every generator covers, plus python-sdk's own apikeys spec for PY_SDK. */
  static Stream<Arguments> fixturesTimesGenerators() {
    Stream<Arguments> shared =
        Stream.concat(FixtureSpecs.ALL.stream(), Stream.of("params"))
            .flatMap(fixture -> SUBJECTS.keySet().stream().map(gen -> Arguments.of(fixture, gen)));
    return Stream.concat(shared, Stream.of(Arguments.of(PYTHON_ONLY_FIXTURE, GeneratorId.PY_SDK)));
  }

  @ParameterizedTest(name = "{0} / {1}")
  @MethodSource("fixturesTimesGenerators")
  void generatedTestsPassInSandbox(String fixture, GeneratorId gen) {
    Subject subject = SUBJECTS.get(gen);
    List<GeneratedFile> files = generate(gen, model(fixture));

    Set<String> testLanguages = testLanguages(files);
    assertThat(testLanguages)
        .as("%s emits %s tests for %s", gen, subject.language(), fixture)
        .containsExactly(subject.language());

    ToolchainContainer.Report report =
        toolchain.check(files, Set.of(subject.language()), testLanguages);
    assertThat(report.results()).isNotEmpty();
    assertThat(report.results())
        .as("report entries")
        .anySatisfy(result -> assertThat(result.tool()).isEqualTo(subject.testTool()));
    assertThat(report.results())
        .allSatisfy(result ->
            assertThat(result.exitCode())
                .as(result.tool() + " in " + result.dir() + "\n" + result.output())
                .isZero());
  }

  @Test
  void aFailingGeneratedTest_isReportedWithItsName() {
    String title = "listPets sends method, path, query, headers and body";
    List<GeneratedFile> files = generate(GeneratorId.TS_SDK, FixtureSpecs.load("petstore"));
    GeneratedFile original = file(files, "/test/pets.test.ts");
    String expectedPath = "+ \"/pets\").pathname";
    int at = original.content().indexOf(expectedPath);
    assertThat(at).as("pets.test.ts expects /pets for listPets").isGreaterThanOrEqualTo(0);
    String broken =
        original.content().substring(0, at)
            + "+ \"/wrong\").pathname"
            + original.content().substring(at + expectedPath.length());
    assertThat(broken).as("the replacement changed pets.test.ts").isNotEqualTo(original.content());

    List<GeneratedFile> brokenFiles =
        files.stream()
            .map(file ->
                file == original
                    ? new GeneratedFile(file.path(), broken, FileKind.GENERATED)
                    : file)
            .toList();
    ToolchainContainer.Report report =
        toolchain.check(brokenFiles, Set.of("typescript"), Set.of("typescript"));

    ToolchainContainer.Result vitest =
        report.results().stream()
            .filter(result -> result.tool().equals("vitest"))
            .findFirst()
            .orElseThrow(() -> new AssertionError("no vitest entry in the report"));
    assertThat(vitest.exitCode()).as(vitest.output()).isNotZero();
    // vitest also prints the titles of passing tests, so only a FAIL line names a failure:
    // exactly one, for the broken test in the broken file.
    List<String> failures =
        vitest.output().lines().filter(line -> line.strip().startsWith("FAIL ")).toList();
    assertThat(failures).as(vitest.output()).hasSize(1);
    assertThat(failures.get(0))
        .as(vitest.output())
        .contains("test/pets.test.ts > ")
        .endsWith(title);
  }

  /** A spec with no operations emits no test files, so no language is listed, and checks pass. */
  @ParameterizedTest(name = "{0} with no operations")
  @EnumSource(
      value = GeneratorId.class,
      names = {"TS_SDK", "PY_SDK", "JAVA_SDK"})
  void aSpecWithNoOperationsEmitsNoTests_andTheChecksPass(GeneratorId gen) {
    Subject subject = SUBJECTS.get(gen);
    List<GeneratedFile> files = generate(gen, FixtureSpecs.load("no-operations"));
    assertThat(testLanguages(files)).isEmpty();

    ToolchainContainer.Report report = toolchain.check(files, Set.of(subject.language()), Set.of());
    assertThat(report.results()).isNotEmpty();
    assertThat(report.results())
        .allSatisfy(result ->
            assertThat(result.exitCode())
                .as(result.tool() + " in " + result.dir() + "\n" + result.output())
                .isZero());
  }

  /** The output-relative test languages: a language is listed once any of its files is a test. */
  private static Set<String> testLanguages(List<GeneratedFile> files) {
    Set<String> languages = new TreeSet<>();
    for (GeneratedFile file : files) {
      String relative = file.path().substring(OUTPUT_DIR.length());
      if (TestPaths.isTestFile(relative)) {
        languages.add(languageOf(relative));
      }
    }
    return languages;
  }

  /** Test paths are {@code sdk/<language>/...}, and the directory names are the check.sh names. */
  private static String languageOf(String relative) {
    return relative.split("/")[1];
  }

  private static GeneratedFile file(List<GeneratedFile> files, String suffix) {
    return files.stream()
        .filter(file -> file.path().endsWith(suffix))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no generated file ending " + suffix));
  }

  private static List<GeneratedFile> generate(GeneratorId gen, ApiModel model) {
    Generator generator = SUBJECTS.get(gen).generator();
    return generator.generate(model, ctx());
  }

  /** A shared fixture, or python-sdk's apikeys spec read from its module. */
  private static ApiModel model(String fixture) {
    return fixture.equals(PYTHON_ONLY_FIXTURE) ? localSpec(fixture) : FixtureSpecs.load(fixture);
  }

  private static ApiModel localSpec(String name) {
    Path file = PYTHON_SDK_SPECS.resolve(name + ".yaml");
    try {
      String raw = Files.readString(file, UTF_8);
      ParseResult result = new SpecParser().parse(raw);
      @Nullable ApiModel model = result.model();
      if (model == null || !result.errors().isEmpty()) {
        throw new IllegalStateException(name + " did not parse: " + result.errors());
      }
      return model;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Every ecosystem is named and tests are on, so each generator emits its test files. */
  private static GeneratorContext ctx() {
    var names = new PackageNames("acme", "petstore-sdk", "petstore", "com.acme", "petstore-sdk");
    return new GeneratorContext(
            OUTPUT_DIR, "1.2.3", names, List.of("typescript", "python", "java"), Optional.empty())
        .withOptions(new GeneratorOptions(null, true));
  }

  /** A generator, the check.sh language it produces, and the test tool that runs its tests. */
  private record Subject(String language, String testTool, Generator generator) {}
}
