package dev.emitkit.gen.docssite;

import dev.emitkit.gen.core.ExampleSynthesizer;
import dev.emitkit.gen.core.FileKind;
import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.Generator;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.GeneratorId;
import dev.emitkit.spec.model.ApiModel;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** Emits a static docs site under {@code {outputDir}docs-site/}, starting with its OpenAPI file. */
public final class DocsSiteGenerator implements Generator {

  @Override
  public GeneratorId id() {
    return GeneratorId.DOCS_SITE;
  }

  @Override
  public List<GeneratedFile> generate(ApiModel model, GeneratorContext ctx) {
    String root = siteRoot(ctx.outputDir());
    String openApi = ExampleSynthesizer.toJson(OpenApiDocument.of(model, ctx));
    return List.of(new GeneratedFile(root + "openapi.json", openApi, FileKind.GENERATED));
  }

  /** {@code outputDir} with trailing slashes normalised to exactly one, then {@code docs-site/}. */
  static String siteRoot(String outputDir) {
    String base = outputDir.replaceAll("/+$", "");
    return (base.isEmpty() ? "" : base + "/") + "docs-site/";
  }

  /**
   * The site's base path: {@code /} when null or blank, else runs of {@code /} collapsed with
   * exactly one leading and one trailing {@code /} kept.
   */
  static String base(@Nullable String basePath) {
    if (basePath == null || basePath.isBlank()) {
      return "/";
    }
    String collapsed = basePath.strip().replaceAll("/+", "/");
    String inner = collapsed.replaceAll("^/|/$", "");
    return inner.isEmpty() ? "/" : "/" + inner + "/";
  }
}
