package dev.emitkit.worker.steps;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.gen.cli.CliGenerator;
import dev.emitkit.gen.core.Generator;
import dev.emitkit.gen.core.GeneratorId;
import dev.emitkit.gen.csharpsdk.CSharpSdkGenerator;
import dev.emitkit.gen.docs.DocsGenerator;
import dev.emitkit.gen.docssite.DocsSiteGenerator;
import dev.emitkit.gen.gosdk.GoSdkGenerator;
import dev.emitkit.gen.javasdk.JavaSdkGenerator;
import dev.emitkit.gen.kotlinsdk.KotlinSdkGenerator;
import dev.emitkit.gen.mcp.McpGenerator;
import dev.emitkit.gen.mock.MockServerGenerator;
import dev.emitkit.gen.postman.PostmanGenerator;
import dev.emitkit.gen.pythonsdk.PythonSdkGenerator;
import dev.emitkit.gen.reactquery.ReactQueryGenerator;
import dev.emitkit.gen.typescriptsdk.TypeScriptSdkGenerator;
import dev.emitkit.gen.workflows.WorkflowsGenerator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public final class GeneratorRegistry {

  private final Map<GeneratorId, Generator> byId = new EnumMap<>(GeneratorId.class);

  public GeneratorRegistry() {
    this(
        List.of(
            new TypeScriptSdkGenerator(),
            new PythonSdkGenerator(),
            new JavaSdkGenerator(),
            new GoSdkGenerator(),
            new CliGenerator(),
            new McpGenerator(),
            new DocsGenerator(),
            new DocsSiteGenerator(),
            new WorkflowsGenerator(),
            new ReactQueryGenerator(),
            new MockServerGenerator(),
            new CSharpSdkGenerator(),
            new KotlinSdkGenerator(),
            new PostmanGenerator()));
  }

  public GeneratorRegistry(List<Generator> generators) {
    generators.forEach(generator -> byId.put(generator.id(), generator));
  }

  public Generator get(GeneratorId id) {
    return byId.get(id);
  }

  /**
   * The generator for {@code id}. Fails with {@code GENERATOR_ERROR} when none is registered,
   * rather than returning null.
   */
  public Generator require(GeneratorId id) {
    Generator generator = byId.get(id);
    if (generator == null) {
      throw new AppException(ErrorCode.GENERATOR_ERROR, "no generator is registered for " + id);
    }
    return generator;
  }
}
