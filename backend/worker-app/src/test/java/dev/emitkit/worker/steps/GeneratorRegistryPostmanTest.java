package dev.emitkit.worker.steps;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.gen.core.GeneratorId;
import dev.emitkit.gen.postman.PostmanGenerator;
import org.junit.jupiter.api.Test;

class GeneratorRegistryPostmanTest {

  @Test
  void defaultRegistry_hasThePostmanGenerator() {
    assertThat(new GeneratorRegistry().require(GeneratorId.POSTMAN))
        .isInstanceOf(PostmanGenerator.class);
  }
}
