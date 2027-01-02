package dev.emitkit.gen.javasdk;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.PackageNames;
import dev.emitkit.gen.core.TemplateOverrides;
import dev.emitkit.gen.core.fixtures.FixtureSpecs;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class JavaSdkOverridesTest {

  private final JavaSdkGenerator generator = new JavaSdkGenerator();

  @Test
  void overrideReplacesBuiltInTemplate() {
    var overrides =
        TemplateOverrides.fromRepoFiles(
            Map.of(".emitkit/templates/java-sdk/README.md.mustache", "CUSTOM\n"));
    var files =
        generator.generate(FixtureSpecs.load("petstore"), ctx().withTemplateOverrides(overrides));
    var plain = generator.generate(FixtureSpecs.load("petstore"), ctx());
    assertThat(file(files, ".emitkit/sdk/java/README.md").content()).isEqualTo("CUSTOM\n");
    assertThat(file(files, ".emitkit/sdk/java/build.gradle.kts").content())
        .isEqualTo(file(plain, ".emitkit/sdk/java/build.gradle.kts").content());
  }

  @Test
  void overrideForAnotherGeneratorChangesNothing() {
    var other =
        TemplateOverrides.fromRepoFiles(
            Map.of(".emitkit/templates/python-sdk/README.md.mustache", "OTHER\n"));
    assertThat(
            generator.generate(FixtureSpecs.load("petstore"), ctx().withTemplateOverrides(other)))
        .isEqualTo(generator.generate(FixtureSpecs.load("petstore"), ctx()));
  }

  private static GeneratorContext ctx() {
    return new GeneratorContext(
        ".emitkit/",
        "1.2.3",
        new PackageNames(null, "petstore-sdk", "petstore", "com.acme", "pets-sdk"),
        List.of("java"),
        Optional.empty());
  }

  private static GeneratedFile file(List<GeneratedFile> files, String path) {
    return files.stream().filter(f -> f.path().equals(path)).findFirst().orElseThrow();
  }
}
