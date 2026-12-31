package dev.emitkit.gen.gosdk;

import dev.emitkit.gen.core.FileKind;
import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.Generator;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.GeneratorId;
import dev.emitkit.gen.core.Templates;
import dev.emitkit.spec.model.ApiModel;
import java.util.List;

/** Emits a Go module under {@code {outputDir}sdk/go/}. Output is byte-stable. */
public final class GoSdkGenerator implements Generator {

  @Override
  public GeneratorId id() {
    return GeneratorId.GO_SDK;
  }

  @Override
  public List<GeneratedFile> generate(ApiModel model, GeneratorContext ctx) {
    GoClientView view = GoClientView.of(model, ctx);
    // Built per call: the overrides come with the context.
    Templates templates = Templates.forGenerator(templateName(), ctx.templateOverrides());
    String root = sdkRoot(ctx.outputDir());
    GoTypeRenderer types = new GoTypeRenderer(model, view);
    return List.of(
        new GeneratedFile(root + "go.mod", templates.render("go.mod", view), FileKind.GENERATED),
        new GeneratedFile(
            root + "client.go", templates.render("client.go", view), FileKind.GENERATED),
        new GeneratedFile(
            root + "errors.go", templates.render("errors.go", view), FileKind.GENERATED),
        new GeneratedFile(
            root + "models.go",
            templates.render("models.go", types.models(view.packageName())),
            FileKind.GENERATED),
        new GeneratedFile(
            root + "custom/doc.go", templates.render("custom-doc.go", view), FileKind.CUSTOM_STUB),
        new GeneratedFile(
            root + "README.md", templates.render("README.md", view), FileKind.GENERATED));
  }

  /** {@code outputDir} with trailing slashes normalised to one, then {@code sdk/go/}. */
  static String sdkRoot(String outputDir) {
    String base = outputDir.replaceAll("/+$", "");
    return (base.isEmpty() ? "" : base + "/") + "sdk/go/";
  }
}
