package dev.emitkit.gen.csharpsdk;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class CSharpNamesTest {

  @Test
  void literalEscapesNextLineAndLineSeparators() {
    assertThat(CSharpNames.literal("a\u0085b\u2028c\u2029d"))
        .isEqualTo("\"a\\u0085b\\u2028c\\u2029d\"");
  }

  @Test
  void literalEscapesEveryControlCharacter() {
    for (int c = 0; c <= 0xFFFF; c++) {
      if (!Character.isISOControl((char) c) && c != 0x2028 && c != 0x2029) {
        continue;
      }
      String literal = CSharpNames.literal(String.valueOf((char) c));
      assertThat(literal.substring(1, literal.length() - 1))
          .as("control character U+%04X", c)
          .doesNotContain(String.valueOf((char) c))
          .isNotEmpty();
    }
  }

  @Test
  void literalKeepsPrintableTextAndEscapesQuotesAndBackslashes() {
    assertThat(CSharpNames.literal("Pet \"Store\" \\ é")).isEqualTo("\"Pet \\\"Store\\\" \\\\ é\"");
  }

  @Test
  void oneLineReplacesNextLineAndLineSeparatorsWithSpaces() {
    assertThat(CSharpNames.oneLine("Pets\u2028Store\u0085Api\u2029 v2"))
        .isEqualTo("Pets Store Api v2");
  }

  @Test
  void typeNameKeepsOnlyCharactersThatCanBeInAnIdentifier() {
    assertThat(CSharpNames.typeName("m²")).isEqualTo("M");
    assertThat(CSharpNames.typeName("²")).isEqualTo("Value");
    assertThat(CSharpNames.typeName("²1")).isEqualTo("_1");
  }

  @Test
  void memberNameUsesTheSameRules() {
    assertThat(CSharpNames.memberName("m²")).isEqualTo("M");
    assertThat(CSharpNames.memberName("²")).isEqualTo("Value");
    assertThat(CSharpNames.memberName("1st")).isEqualTo("_1st");
  }
}
