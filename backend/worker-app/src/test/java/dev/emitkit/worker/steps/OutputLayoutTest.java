package dev.emitkit.worker.steps;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceKind;
import org.junit.jupiter.api.Test;

class OutputLayoutTest {

  private static SpecSource source(String slug) {
    return new SpecSource(null, "proj", slug, slug, SpecSourceKind.REPO_FILE, "openapi.yaml", null);
  }

  @Test
  void defaultSource_keepsRoot() {
    assertThat(OutputLayout.outputDir(".emitkit/", source("default"))).isEqualTo(".emitkit/");
  }

  @Test
  void otherSlug_addsSegmentAfterRoot() {
    assertThat(OutputLayout.outputDir(".emitkit/", source("billing")))
        .isEqualTo(".emitkit/billing/");
  }

  @Test
  void rootWithoutTrailingSlash_isNormalised() {
    assertThat(OutputLayout.outputDir("gen", source("billing"))).isEqualTo("gen/billing/");
  }
}
