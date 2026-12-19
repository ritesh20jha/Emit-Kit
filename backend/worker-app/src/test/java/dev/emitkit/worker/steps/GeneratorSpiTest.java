package dev.emitkit.worker.steps;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.Generator;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.GeneratorId;
import dev.emitkit.spec.model.ApiModel;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class GeneratorSpiTest {

  private static final Map<GeneratorId, String> TEMPLATE_NAMES =
      Map.ofEntries(
          Map.entry(GeneratorId.TS_SDK, "typescript-sdk"),
          Map.entry(GeneratorId.PY_SDK, "python-sdk"),
          Map.entry(GeneratorId.JAVA_SDK, "java-sdk"),
          Map.entry(GeneratorId.CSHARP_SDK, "csharp-sdk"),
          Map.entry(GeneratorId.GO_SDK, "go-sdk"),
          Map.entry(GeneratorId.KOTLIN_SDK, "kotlin-sdk"),
          Map.entry(GeneratorId.CLI, "cli"),
          Map.entry(GeneratorId.MCP, "mcp"),
          Map.entry(GeneratorId.DOCS, "docs"),
          Map.entry(GeneratorId.WORKFLOWS, "workflows"));
          Map.entry(GeneratorId.REACT_QUERY, "react-query"));

  @Test
  void everyV1GeneratorDeclaresItsTemplateNameAndContract() {
    GeneratorRegistry registry = new GeneratorRegistry();

    for (GeneratorId id : TEMPLATE_NAMES.keySet()) {
      Generator generator = registry.get(id);

      assertThat(generator.templateName()).as(id.name()).isEqualTo(TEMPLATE_NAMES.get(id));
      assertThat(generator.templateContractVersion()).as(id.name()).isEqualTo(1);
    }
  }

  @Test
  void defaultTemplateNameDerivesFromId() {
    Generator stub = new StubGenerator(GeneratorId.JAVA_SDK);

    assertThat(stub.templateName()).isEqualTo("java-sdk");
    assertThat(stub.templateContractVersion()).isEqualTo(1);
  }

  private record StubGenerator(GeneratorId id) implements Generator {
    @Override
    public List<GeneratedFile> generate(ApiModel model, GeneratorContext ctx) {
      return List.of();
    }
  }
}
