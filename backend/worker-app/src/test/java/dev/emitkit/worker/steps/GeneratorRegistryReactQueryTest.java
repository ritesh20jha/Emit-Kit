package dev.emitkit.worker.steps;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.gen.core.GeneratorId;
import dev.emitkit.gen.reactquery.ReactQueryGenerator;
import org.junit.jupiter.api.Test;

class GeneratorRegistryReactQueryTest {

  @Test
  void reactQueryGeneratorIsRegistered() {
    assertThat(new GeneratorRegistry().require(GeneratorId.REACT_QUERY))
        .isInstanceOf(ReactQueryGenerator.class);
  }
}
