package dev.emitkit.gen.workflows;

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

class WorkflowsOverridesTest {

  private final WorkflowsGenerator generator = new WorkflowsGenerator();

  @Test
  void overrideReplacesBuiltInTemplate() {
    var overrides =
        TemplateOverrides.fromRepoFiles(
            Map.of(".emitkit/templates/workflows/publish-npm.yml.mustache", "CUSTOM\n"));
    var files =
        generator.generate(FixtureSpecs.load("petstore"), ctx().withTemplateOverrides(overrides));
    var plain = generator.generate(FixtureSpecs.load("petstore"), ctx());
    assertThat(file(files, ".github/workflows/emitkit-publish-npm.yml").content())
        .isEqualTo("CUSTOM\n");
    assertThat(file(files, ".github/workflows/emitkit-publish-pypi.yml").content())
        .isEqualTo(file(plain, ".github/workflows/emitkit-publish-pypi.yml").content());
  }

  @Test
  void overrideForAnotherGeneratorChangesNothing() {
    var other =
        TemplateOverrides.fromRepoFiles(
            Map.of(".emitkit/templates/cli/publish-npm.yml.mustache", "OTHER\n"));
    assertThat(
            generator.generate(FixtureSpecs.load("petstore"), ctx().withTemplateOverrides(other)))
        .isEqualTo(generator.generate(FixtureSpecs.load("petstore"), ctx()));
  }

  private static GeneratorContext ctx() {
    return new GeneratorContext(
        ".emitkit/",
        "1.2.3",
        new PackageNames("acme", "petstore", "petstore", "dev.acme", "petstore"),
        List.of("typescript", "python"),
        Optional.empty());
  }

  private static GeneratedFile file(List<GeneratedFile> files, String path) {
    return files.stream().filter(f -> f.path().equals(path)).findFirst().orElseThrow();
  }
}
