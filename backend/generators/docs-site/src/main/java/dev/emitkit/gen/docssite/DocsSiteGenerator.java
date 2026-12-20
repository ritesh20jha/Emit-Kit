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

/**
 * Emits a static docs site under {@code {outputDir}docs-site/}: the OpenAPI file, the Scalar
 * reference page, the Markdown docs as HTML pages, and a GitHub Pages workflow at the repository
 * root.
 */
public final class DocsSiteGenerator implements Generator {

  /** The pinned Scalar release. The exact version: no range and no {@code latest}. */
  private static final String SCALAR_VERSION = "1.87.0";

  private static final String SCALAR_SRC =
      "https://cdn.jsdelivr.net/npm/@scalar/api-reference@"
          + SCALAR_VERSION
          + "/dist/browser/standalone.js";

  /** The Pages workflow sits at the repository root, whatever the output directory is. */
  private static final String WORKFLOW_PATH = ".github/workflows/emitkit-docs-pages.yml";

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
    Map<String, Object> indexView =
        Map.of(
            "titleHtml", Html.escape(model.info().title()),
            "dataUrlHtml", Html.escape(base + "openapi.json"),
            "scalarSrcHtml", Html.escape(SCALAR_SRC),
            "pages", nav);
    files.add(
        new GeneratedFile(
            root + "index.html", templates.render("index.html", indexView), FileKind.GENERATED));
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
    Map<String, Object> workflowView = Map.of("uploadPath", yamlString(root.replaceAll("/$", "")));
    files.add(
        new GeneratedFile(
            WORKFLOW_PATH,
            templates.render("emitkit-docs-pages.yml", workflowView),
            FileKind.GENERATED));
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
   * Renders {@code value} as a double-quoted YAML scalar. Backslashes, quotes and control or
   * line-break characters are escaped so no value can change the structure of the workflow. A
   * private copy of {@code WorkflowsGenerator.yamlString}: the generator modules do not share code.
   */
  private static String yamlString(String value) {
    StringBuilder out = new StringBuilder("\"");
    for (char c : value.toCharArray()) {
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        default -> {
          if (needsUnicodeEscape(c)) {
            out.append(String.format("\\u%04X", (int) c));
          } else {
            out.append(c);
          }
        }
      }
    }
    return out.append('"').toString();
  }

  private static boolean needsUnicodeEscape(char c) {
    return c < 0x20 || (c >= 0x7F && c <= 0x9F) || c == 0x2028 || c == 0x2029 || c == 0xFEFF;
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
