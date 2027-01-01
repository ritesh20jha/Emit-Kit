package dev.emitkit.gen.kotlinsdk;

import dev.emitkit.gen.core.FileKind;
import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.Generator;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.GeneratorId;
import dev.emitkit.gen.core.Templates;
import dev.emitkit.spec.model.ApiModel;
import java.util.ArrayList;
import java.util.List;

/** Emits a Gradle project under {@code {outputDir}sdk/kotlin/}. Output is byte-stable. */
public final class KotlinSdkGenerator implements Generator {

  @Override
  public GeneratorId id() {
    return GeneratorId.KOTLIN_SDK;
  }

  @Override
  public List<GeneratedFile> generate(ApiModel model, GeneratorContext ctx) {
    KotlinClientView view = KotlinClientView.of(model, ctx);
    // Built per call: the overrides come with the context.
    Templates templates = Templates.forGenerator(templateName(), ctx.templateOverrides());
    String root = sdkRoot(ctx.outputDir());
    String src = root + "src/main/kotlin/" + view.packageName().replace('.', '/') + "/";
    List<GeneratedFile> files =
        new ArrayList<>(
            List.of(
                new GeneratedFile(
                    root + "build.gradle.kts",
                    templates.render("build.gradle.kts", view),
                    FileKind.GENERATED),
                new GeneratedFile(
                    root + "settings.gradle.kts",
                    templates.render("settings.gradle.kts", view),
                    FileKind.GENERATED),
                new GeneratedFile(
                    root + ".editorconfig",
                    templates.render("editorconfig", view),
                    FileKind.GENERATED),
                new GeneratedFile(
                    src + view.clientName() + ".kt",
                    templates.render("client.kt", view),
                    FileKind.GENERATED),
                new GeneratedFile(
                    src + "ClientConfig.kt",
                    templates.render("client-config.kt", view),
                    FileKind.GENERATED),
                new GeneratedFile(
                    src + "ApiException.kt",
                    templates.render("api-exception.kt", view),
                    FileKind.GENERATED),
                new GeneratedFile(
                    src + "Transport.kt",
                    templates.render("transport.kt", view),
                    FileKind.GENERATED),
                new GeneratedFile(
                    src + "custom/CustomExtensions.kt",
                    templates.render("custom.kt", view),
                    FileKind.CUSTOM_STUB),
                new GeneratedFile(
                    root + "README.md", templates.render("README.md", view), FileKind.GENERATED)));
    KotlinTypeRenderer types =
        new KotlinTypeRenderer(model, view.packageName(), view.clientName(), templates);
    // The resources name the inline types of their operations, so they come before the models.
    for (KotlinResourceRenderer.ResourceFile file :
        KotlinResourceRenderer.files(
            model, view.packageName(), view.clientName(), types, templates)) {
      files.add(
          new GeneratedFile(
              src + "resources/" + file.name() + ".kt", file.content(), FileKind.GENERATED));
    }
    for (KotlinTypeRenderer.ModelFile file : types.files()) {
      files.add(
          new GeneratedFile(
              src + "model/" + file.name() + ".kt", file.content(), FileKind.GENERATED));
    }
    return List.copyOf(files);
  }

  /** {@code outputDir} with trailing slashes normalised to one, then {@code sdk/kotlin/}. */
  static String sdkRoot(String outputDir) {
    String base = outputDir.replaceAll("/+$", "");
    return (base.isEmpty() ? "" : base + "/") + "sdk/kotlin/";
  }
}
