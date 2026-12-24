package dev.emitkit.worker.steps;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.gen.core.GeneratorId;
import dev.emitkit.gen.docssite.DocsSiteGenerator;
import org.junit.jupiter.api.Test;

class GeneratorRegistryDocsSiteTest {

  @Test
  void defaultRegistry_hasTheDocsSiteGenerator() {
    assertThat(new GeneratorRegistry().require(GeneratorId.DOCS_SITE))
        .isInstanceOf(DocsSiteGenerator.class);
  }
}
