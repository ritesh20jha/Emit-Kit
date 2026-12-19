package dev.emitkit.gen.kotlinsdk;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;

class KotlinNamesTest {

  @Test
  void literalEscapesQuotesBackslashesAndDollars() {
    assertThat(KotlinNames.literal("a\"b\\c$d")).isEqualTo("\"a\\\"b\\\\c\\$d\"");
  }

  @Test
  void literalEscapesNewLineCarriageReturnAndTab() {
    assertThat(KotlinNames.literal("a\nb\rc\td")).isEqualTo("\"a\\nb\\rc\\td\"");
  }

  @Test
  void literalEscapesControlCharactersAndLineSeparators() {
    assertThat(KotlinNames.literal("\u0001\u007f\u2028\u2029"))
        .isEqualTo("\"\\u0001\\u007f\\u2028\\u2029\"");
  }

  @Test
  void literalKeepsPrintableText() {
    assertThat(KotlinNames.literal("Pet Store \u00e9")).isEqualTo("\"Pet Store \u00e9\"");
  }

  @Test
  void oneLineCollapsesLineBreaksAndSeparatorsToSpaces() {
    assertThat(KotlinNames.oneLine("Pets\u2028Store\u0085Api\u2029\n v2"))
        .isEqualTo("Pets Store Api v2");
  }

  @Test
  void oneLineBreaksBlockCommentMarkers() {
    assertThat(KotlinNames.oneLine("a */ /* b")).isEqualTo("a * / / * b");
    assertThat(KotlinNames.oneLine("a*/b/*c")).isEqualTo("a* /b/ *c");
  }

  @Test
  void packageOfSanitisesEachSegment() {
    assertThat(KotlinNames.packageOf("com.acme", "pets-kt")).isEqualTo("com.acme.petskt");
    assertThat(KotlinNames.packageOf("com.fun", "2pets")).isEqualTo("com.fun_._2pets");
    assertThat(KotlinNames.packageOf("com.acme", "---")).isEqualTo("com.acme.sdk");
  }

  @Test
  void packageOfSuffixesKotlinHardKeywords() {
    assertThat(KotlinNames.packageOf("com.acme", "class")).isEqualTo("com.acme.class_");
    assertThat(KotlinNames.packageOf("com.acme", "2fa")).isEqualTo("com.acme._2fa");
  }

  @Test
  void safeTypeNameAppendsModelToClashes() {
    assertThat(KotlinNames.safeTypeName("String", Set.of())).isEqualTo("StringModel");
    assertThat(KotlinNames.safeTypeName("ClientConfig", Set.of())).isEqualTo("ClientConfigModel");
    assertThat(KotlinNames.safeTypeName("Pet", Set.of())).isEqualTo("Pet");
    assertThat(KotlinNames.safeTypeName("Pet", Set.of("Pet"))).isEqualTo("PetModel");
    assertThat(KotlinNames.safeTypeName("Pet", Set.of("Pet", "PetModel")))
        .isEqualTo("PetModelModel");
  }
}
