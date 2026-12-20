package dev.emitkit.gen.docssite;

import java.util.List;
import java.util.Map;
import org.commonmark.Extension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.Code;
import org.commonmark.node.Heading;
import org.commonmark.node.HtmlInline;
import org.commonmark.node.Link;
import org.commonmark.node.Node;
import org.commonmark.node.Text;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.AttributeProvider;
import org.commonmark.renderer.html.HtmlRenderer;
import org.jspecify.annotations.Nullable;

/**
 * Renders the Markdown API docs as HTML page bodies. The spec text is untrusted: raw HTML is
 * escaped and unsafe URLs are sanitised. Relative links to {@code .md} files point at the pages.
 */
final class MarkdownPages {

  private static final List<Extension> EXTENSIONS = List.of(TablesExtension.create());
  private static final Parser PARSER = Parser.builder().extensions(EXTENSIONS).build();

  /** A rendered page: its file stem, its escaped title and its body HTML. */
  record Page(String stem, String titleHtml, String bodyHtml) {}

  private MarkdownPages() {}

  /**
   * Renders one Markdown file. The title is the plain text of its first level-1 heading, or the
   * stem when there is none.
   *
   * @param base the site's base path, such as {@code /} or {@code /emitkit/}
   */
  static Page render(String stem, String markdown, String base) {
    Node doc = PARSER.parse(markdown);
    HtmlRenderer renderer =
        HtmlRenderer.builder()
            .extensions(EXTENSIONS)
            .escapeHtml(true)
            .sanitizeUrls(true)
            .attributeProviderFactory(context -> new PageLinks(base))
            .build();
    @Nullable String heading = firstHeading(doc);
    return new Page(stem, Html.escape(heading == null ? stem : heading), renderer.render(doc));
  }

  /** The plain text of the first level-1 heading in document order, or null when there is none. */
  private static @Nullable String firstHeading(Node node) {
    for (Node child = node.getFirstChild(); child != null; child = child.getNext()) {
      if (child instanceof Heading heading && heading.getLevel() == 1) {
        return plainText(heading);
      }
      @Nullable String found = firstHeading(child);
      if (found != null) {
        return found;
      }
    }
    return null;
  }

  private static String plainText(Node node) {
    var text = new StringBuilder();
    for (Node child = node.getFirstChild(); child != null; child = child.getNext()) {
      if (child instanceof Text t) {
        text.append(t.getLiteral());
      } else if (child instanceof Code code) {
        text.append(code.getLiteral());
      } else if (child instanceof HtmlInline inline) {
        text.append(inline.getLiteral());
      } else {
        text.append(plainText(child));
      }
    }
    return text.toString();
  }

  /** Points a relative link to a {@code .md} file at the rendered page of the same name. */
  private record PageLinks(String base) implements AttributeProvider {

    @Override
    public void setAttributes(Node node, String tagName, Map<String, String> attributes) {
      String href = attributes.get("href");
      if (node instanceof Link && href != null && isRelativeMarkdown(href)) {
        String file = href.substring(href.lastIndexOf('/') + 1, href.length() - ".md".length());
        attributes.put("href", base + "docs/" + file + ".html");
      }
    }

    private static boolean isRelativeMarkdown(String href) {
      return href.endsWith(".md")
          && !href.contains(":")
          && !href.startsWith("/")
          && !href.startsWith("#");
    }
  }
}
