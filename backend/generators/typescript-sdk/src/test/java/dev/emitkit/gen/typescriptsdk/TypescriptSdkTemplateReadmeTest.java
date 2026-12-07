package dev.emitkit.gen.typescriptsdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.gen.core.Templates;
import dev.emitkit.gen.core.templates.TemplateReadme;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

class TypescriptSdkTemplateReadmeTest {

  private static final String GENERATOR = "typescript-sdk";

  @Test
  void readmeDeclaresTheGeneratorsContractVersion() {
    var readme = TemplateReadme.parse(load(GENERATOR + "/README.md"));
    assertThat(readme.contractVersion())
        .isEqualTo(new TypeScriptSdkGenerator().templateContractVersion());
  }

  @Test
  void everyTagUsedInABuiltInTemplateIsDocumented() {
    var readme = TemplateReadme.parse(load(GENERATOR + "/README.md"));
    var used = new TreeSet<String>();
    for (String template : TemplateReadme.templateNames(GENERATOR)) {
      used.addAll(TemplateReadme.tagNames(load(GENERATOR + "/" + template + ".mustache")));
    }
    assertThat(used).isNotEmpty();
    assertThat(readme.documentedVariables()).containsAll(used);
  }

  @Test
  void everyBuiltInTemplateIsListed() {
    Set<String> listed = new TreeSet<>();
    boolean inSection = false;
    for (String line : load(GENERATOR + "/README.md").split("\n")) {
      String trimmed = line.strip();
      if (trimmed.equals("## Templates")) {
        inSection = true;
        continue;
      }
      if (inSection && trimmed.startsWith("## ")) {
        break;
      }
      if (inSection && trimmed.startsWith("|")) {
        listed.add(trimmed.split("\\|", -1)[1].strip().replace("`", ""));
      }
    }
    assertThat(listed).containsAll(TemplateReadme.templateNames(GENERATOR));
  }

  @Test
  void readmeIsNotRenderedAsATemplate() {
    assertThatThrownBy(() -> Templates.forGenerator(GENERATOR).render("README", Map.of()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Template not found");
  }

  private static String load(String path) {
    String resource = "templates/" + path;
    try (InputStream in =
        TypescriptSdkTemplateReadmeTest.class.getClassLoader().getResourceAsStream(resource)) {
      if (in == null) {
        throw new IllegalStateException("classpath resource not found: " + resource);
      }
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException("cannot read " + resource, e);
    }
  }
}
