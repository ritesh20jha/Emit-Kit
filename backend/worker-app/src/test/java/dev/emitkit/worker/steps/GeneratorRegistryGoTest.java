package dev.emitkit.worker.steps;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.gen.core.GeneratorId;
import dev.emitkit.gen.gosdk.GoSdkGenerator;
import org.junit.jupiter.api.Test;

class GeneratorRegistryGoTest {

  @Test
  void defaultRegistry_hasTheGoGenerator() {
    assertThat(new GeneratorRegistry().require(GeneratorId.GO_SDK))
        .isInstanceOf(GoSdkGenerator.class);
  }
}
