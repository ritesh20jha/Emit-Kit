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
      Map.of(
          GeneratorId.TS_SDK, "typescript-sdk",
          GeneratorId.PY_SDK, "python-sdk",
          GeneratorId.JAVA_SDK, "java-sdk",
          GeneratorId.CSHARP_SDK, "csharp-sdk",
          GeneratorId.GO_SDK, "go-sdk",
          GeneratorId.CLI, "cli",
          GeneratorId.MCP, "mcp",
          GeneratorId.DOCS, "docs",
          GeneratorId.WORKFLOWS, "workflows",
          GeneratorId.REACT_QUERY, "react-query");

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
