package dev.emitkit.gen.typescriptsdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.gen.core.Templates;
import dev.emitkit.gen.core.templates.TemplateReadme;
import java.util.Map;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

class TypescriptSdkTemplateReadmeTest {

  private static final String GENERATOR = "typescript-sdk";

  @Test
  void readmeDeclaresTheGeneratorsContractVersion() {
    var readme = TemplateReadme.parse(TemplateReadme.resource(GENERATOR + "/README.md"));
    assertThat(readme.contractVersion())
        .isEqualTo(new TypeScriptSdkGenerator().templateContractVersion());
  }

  @Test
  void everyTagUsedInABuiltInTemplateIsDocumented() {
    var readme = TemplateReadme.parse(TemplateReadme.resource(GENERATOR + "/README.md"));
    var used = new TreeSet<String>();
    for (String template : TemplateReadme.templateNames(GENERATOR)) {
      used.addAll(
          TemplateReadme.tagNames(
              TemplateReadme.resource(GENERATOR + "/" + template + ".mustache")));
    }
    assertThat(used).isNotEmpty();
    assertThat(readme.documentedVariables()).containsAll(used);
  }

  @Test
  void everyBuiltInTemplateIsListed() {
    var listed = TemplateReadme.listedTemplates(TemplateReadme.resource(GENERATOR + "/README.md"));
    assertThat(listed).containsExactlyInAnyOrderElementsOf(TemplateReadme.templateNames(GENERATOR));
  }

  @Test
  void readmeIsNotRenderedAsATemplate() {
    assertThatThrownBy(() -> Templates.forGenerator(GENERATOR).render("README", Map.of()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Template not found");
  }
}
