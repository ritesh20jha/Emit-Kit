package dev.emitkit.gen.typescriptsdk;

import dev.emitkit.gen.core.FileKind;
import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.Generator;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.GeneratorId;
import dev.emitkit.gen.core.Templates;
import dev.emitkit.spec.model.ApiModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Emits a TypeScript SDK package under {@code {outputDir}sdk/typescript/}: the client with auth and
 * retries, the error hierarchy, the schema types, one resource class per tag, package metadata, and
 * a user-owned custom stub.
 *
 * <p>Output is byte-stable: collections keep model order and no timestamps are written.
 */
public final class TypeScriptSdkGenerator implements Generator {

  @Override
  public GeneratorId id() {
    return GeneratorId.TS_SDK;
  }

  @Override
  public String templateName() {
    return "typescript-sdk";
  }

  @Override
  public List<GeneratedFile> generate(ApiModel model, GeneratorContext ctx) {
    Templates templates = Templates.forGenerator(templateName(), ctx.templateOverrides());
    TsClientView view = TsClientView.of(model, ctx);
    TsNames names = TsNames.of(model, view.className());
    String root = sdkRoot(ctx.outputDir());
    List<GeneratedFile> files = new ArrayList<>();
    files.add(generated(templates, root + "package.json", "package.json", view));
    files.add(generated(templates, root + "tsconfig.json", "tsconfig.json", view));
    files.add(generated(templates, root + "README.md", "README.md", view));
    files.add(generated(templates, root + "src/client.ts", "client.ts", view));
    files.add(generated(templates, root + "src/errors.ts", "errors.ts", view));
    files.add(generated(templates, root + "src/index.ts", "index.ts", view));
    files.add(
        new GeneratedFile(
            root + "src/custom/index.ts",
            templates.render("custom-index.ts", view),
            FileKind.CUSTOM_STUB));
    files.add(
        new GeneratedFile(
            root + "src/types.ts", types(templates, model, names), FileKind.GENERATED));
    for (TsResources.Group group : view.resources()) {
      files.add(
          new GeneratedFile(
              root + "src/resources/" + group.file() + ".ts",
              TsResources.render(templates, group, names),
              FileKind.GENERATED));
    }
    if (ctx.options().generateTests()) {
      files.addAll(TsTests.files(model, view, root, templates));
    }
    return List.copyOf(files);
  }

  /** The schema declarations; a module with no schemas still exports nothing, so it stays valid. */
  private static String types(Templates templates, ApiModel model, TsNames names) {
    String declarations = TsTypeRenderer.declarations(model, names);
    return templates.render(
        "types.ts",
        Map.of("declarations", declarations.isEmpty() ? "\nexport {};\n" : declarations));
  }

  private static GeneratedFile generated(
      Templates templates, String path, String template, TsClientView view) {
    return new GeneratedFile(path, templates.render(template, view), FileKind.GENERATED);
  }

  /**
   * {@code outputDir} with any trailing slashes normalised to exactly one, then {@code
   * sdk/typescript/}.
   */
  static String sdkRoot(String outputDir) {
    String base = outputDir.replaceAll("/+$", "");
    return (base.isEmpty() ? "" : base + "/") + "sdk/typescript/";
  }
}
