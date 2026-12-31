package dev.emitkit.gen.csharpsdk;

import dev.emitkit.gen.core.FileKind;
import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.Generator;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.GeneratorId;
import dev.emitkit.gen.core.Templates;
import dev.emitkit.spec.model.ApiModel;
import java.util.ArrayList;
import java.util.List;

/** Emits a .NET 8 project under {@code {outputDir}sdk/csharp/}. Output is byte-stable. */
public final class CSharpSdkGenerator implements Generator {

  @Override
  public GeneratorId id() {
    return GeneratorId.CSHARP_SDK;
  }

  @Override
  public List<GeneratedFile> generate(ApiModel model, GeneratorContext ctx) {
    CSharpClientView view = CSharpClientView.of(model, ctx);
    // Built per call: the overrides come with the context.
    Templates templates = Templates.forGenerator(templateName(), ctx.templateOverrides());
    String root = sdkRoot(ctx.outputDir());
    var types = new CSharpTypeRenderer(model, view.namespace(), view.clientName());
    // Every type is requested before the model files are read: they claim the inline names.
    List<CSharpResourceRenderer.Resource> resources =
        CSharpResourceRenderer.resources(model, types, view.clientName());
    List<CSharpTypeRenderer.ModelFile> modelFiles = types.files();
    List<GeneratedFile> files =
        new ArrayList<>(
            List.of(
                new GeneratedFile(
                    root + view.packageId() + ".csproj",
                    templates.render("project.csproj", view),
                    FileKind.GENERATED),
                new GeneratedFile(
                    root + view.clientName() + ".cs",
                    templates.render("client.cs", view),
                    FileKind.GENERATED),
                new GeneratedFile(
                    root + "ClientOptions.cs",
                    templates.render("client-options.cs", view),
                    FileKind.GENERATED),
                new GeneratedFile(
                    root + "ApiException.cs",
                    templates.render("api-exception.cs", view),
                    FileKind.GENERATED),
                new GeneratedFile(
                    root + "Internal/Transport.cs",
                    templates.render("transport.cs", view),
                    FileKind.GENERATED),
                new GeneratedFile(
                    root + "Custom/CustomClient.cs",
                    templates.render("custom-client.cs", view),
                    FileKind.CUSTOM_STUB),
                new GeneratedFile(
                    root + "README.md", templates.render("README.md", view), FileKind.GENERATED)));
    for (CSharpResourceRenderer.Resource resource : resources) {
      files.add(
          new GeneratedFile(
              root + "Resources/" + resource.className() + ".cs",
              templates.render(
                  "resource.cs",
                  CSharpResourceRenderer.view(
                      resource, view.namespace(), view.clientName(), !modelFiles.isEmpty())),
              FileKind.GENERATED));
    }
    for (CSharpTypeRenderer.ModelFile file : modelFiles) {
      files.add(
          new GeneratedFile(
              root + "Models/" + file.typeName() + ".cs",
              templates.render(file.template(), file.view()),
              FileKind.GENERATED));
    }
    return files;
  }

  /** {@code outputDir} with trailing slashes normalised to one, then {@code sdk/csharp/}. */
  static String sdkRoot(String outputDir) {
    String base = outputDir.replaceAll("/+$", "");
    return (base.isEmpty() ? "" : base + "/") + "sdk/csharp/";
  }
}
