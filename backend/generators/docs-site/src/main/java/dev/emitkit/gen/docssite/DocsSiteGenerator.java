package dev.emitkit.gen.docssite;

import dev.emitkit.gen.core.ExampleSynthesizer;
import dev.emitkit.gen.core.FileKind;
import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.Generator;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.GeneratorId;
import dev.emitkit.gen.core.Templates;
import dev.emitkit.gen.docs.DocsGenerator;
import dev.emitkit.spec.model.ApiModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
    String base = base(ctx.options().docsSiteBasePath());
    String openApi = ExampleSynthesizer.toJson(OpenApiDocument.of(model, ctx));
    var files = new ArrayList<GeneratedFile>();
    files.add(new GeneratedFile(root + "openapi.json", openApi, FileKind.GENERATED));

    Templates templates = Templates.forGenerator("docs-site", ctx.templateOverrides());
    List<MarkdownPages.Page> pages = pages(model, ctx, base);
    List<Map<String, String>> nav = nav(base, pages);
    for (MarkdownPages.Page page : pages) {
      Map<String, Object> view =
          Map.of(
              "titleHtml", page.titleHtml(),
              "bodyHtml", page.bodyHtml(),
              "nav", nav,
              "indexHrefHtml", Html.escape(base));
      files.add(
          new GeneratedFile(
              root + "docs/" + page.stem() + ".html",
              templates.render("page.html", view),
              FileKind.GENERATED));
    }
    return List.copyOf(files);
  }

  /** The Markdown docs, in {@link DocsGenerator}'s order: {@code index} first, then the tags. */
  private static List<MarkdownPages.Page> pages(ApiModel model, GeneratorContext ctx, String base) {
    // The AI assistant is left out on purpose: one run never makes a second AI call.
    GeneratorContext siteCtx =
        new GeneratorContext(
                ctx.outputDir(), ctx.version(), ctx.names(), ctx.sdkLanguages(), Optional.empty())
            .withOptions(ctx.options())
            .withTemplateOverrides(ctx.templateOverrides());
    var pages = new ArrayList<MarkdownPages.Page>();
    for (GeneratedFile markdown : new DocsGenerator().generate(model, siteCtx)) {
      String file = markdown.path().substring(markdown.path().lastIndexOf('/') + 1);
      String stem = file.substring(0, file.length() - ".md".length());
      pages.add(MarkdownPages.render(stem, markdown.content(), base));
    }
    return List.copyOf(pages);
  }

  /** One nav link per page, in page order. Every page and the API reference share the list. */
  private static List<Map<String, String>> nav(String base, List<MarkdownPages.Page> pages) {
    return pages.stream()
        .map(page ->
            Map.of(
                "hrefHtml", Html.escape(base + "docs/" + page.stem() + ".html"),
                "labelHtml", page.titleHtml()))
        .toList();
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
