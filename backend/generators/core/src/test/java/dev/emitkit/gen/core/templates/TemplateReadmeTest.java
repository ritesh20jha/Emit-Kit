package dev.emitkit.gen.core.templates;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class TemplateReadmeTest {

  private static final String README =
      """
      # dummy templates

      Template contract version: 3

      Emits one file.

      ## Templates

      | Template | Output |
      |---|---|
      | `hello` | `hello.txt` |

      ## Context variables

      | Variable | Type | Description |
      |---|---|---|
      | `name` | string | who to greet |
      | `items` | list | one per item; `label` inside it |
      | `label` | string | item label, inside `items` |
      """;

  @Test
  void readsContractVersion() {
    assertThat(TemplateReadme.parse(README).contractVersion()).isEqualTo(3);
  }

  @Test
  void readsDocumentedVariables() {
    assertThat(TemplateReadme.parse(README).documentedVariables())
        .containsExactlyInAnyOrder("name", "items", "label");
  }

  @Test
  void variableTableEndsAtFirstNonTableLine() {
    String readme =
        README.replace(
            "| `label` | string | item label, inside `items` |\n",
            "| `label` | string | item label, inside `items` |\n\nNot a row: | `ghost` | x | y |\n");
    assertThat(TemplateReadme.parse(readme).documentedVariables())
        .containsExactlyInAnyOrder("name", "items", "label");
  }

  @Test
  void missingContractLine_throws() {
    String readme = README.replace("Template contract version: 3\n", "");
    assertThatThrownBy(() -> TemplateReadme.parse(readme))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Template contract version");
  }

  @Test
  void missingContextTable_throws() {
    String readme = README.replace("## Context variables", "## Variables");
    assertThatThrownBy(() -> TemplateReadme.parse(readme))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("## Context variables");
  }

  @Test
  void tagNames_skipsCommentsPartialsAndClosers() {
    assertThat(TemplateReadme.tagNames("{{! c }}{{a}}{{#b}}{{.}}{{/b}}{{^c}}{{>p}}{{{d}}}{{&e}}"))
        .containsExactlyInAnyOrder("a", "b", "c", "d", "e");
  }

  @Test
  void tagNames_followsDelimiterSwitch() {
    // The v1 workflows templates start with {{=<% %>=}} so that GitHub's ${{ secrets.X }} stays
    // literal text.
    assertThat(
            TemplateReadme.tagNames(
                "{{=<% %>=}}\nname: <% name %>\n${{ secrets.NPM_TOKEN }} <%#x%><% y %><%/x%>"))
        .containsExactlyInAnyOrder("name", "x", "y");
  }

  @Test
  void tagNames_trimsWhitespaceInsideTags() {
    assertThat(TemplateReadme.tagNames("{{ a }}{{# b }}")).containsExactlyInAnyOrder("a", "b");
  }

  @Test
  void tagNames_commentMaySpanLines() {
    assertThat(TemplateReadme.tagNames("{{!\n  {{notAName}}\n}}{{real}}")).containsExactly("real");
  }

  @Test
  void tagNames_keepsDottedNames() {
    assertThat(TemplateReadme.tagNames("{{#items}}{{label.text}}{{/items}}"))
        .containsExactlyInAnyOrder("items", "label.text");
  }

  @Test
  void tagNames_stopsAtUnterminatedTag() {
    assertThat(TemplateReadme.tagNames("{{a}} {{b")).containsExactly("a");
  }

  @Test
  void tagNames_tripleMustacheNeedsDefaultDelimiters() {
    // After the switch, "{{{x}}}" is plain text; only the <% y %> tag is a name.
    assertThat(TemplateReadme.tagNames("{{=<% %>=}}{{{x}}}<% y %>")).containsExactly("y");
  }

  @Test
  void templateNames_listsDummyTemplatesSorted() {
    assertThat(TemplateReadme.templateNames("dummy")).containsExactly("bye", "hello");
  }
}
