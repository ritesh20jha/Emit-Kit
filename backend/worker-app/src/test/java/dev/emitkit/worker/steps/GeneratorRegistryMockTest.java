package dev.emitkit.worker.steps;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.gen.core.GeneratorId;
import dev.emitkit.gen.mock.MockServerGenerator;
import org.junit.jupiter.api.Test;

class GeneratorRegistryMockTest {

  @Test
  void mockGeneratorIsRegistered() {
    assertThat(new GeneratorRegistry().require(GeneratorId.MOCK))
        .isInstanceOf(MockServerGenerator.class);
  }
}
