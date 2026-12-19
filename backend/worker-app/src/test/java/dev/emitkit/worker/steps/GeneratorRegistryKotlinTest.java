package dev.emitkit.worker.steps;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.gen.core.GeneratorId;
import dev.emitkit.gen.kotlinsdk.KotlinSdkGenerator;
import org.junit.jupiter.api.Test;

class GeneratorRegistryKotlinTest {

  @Test
  void kotlinGeneratorIsRegistered() {
    assertThat(new GeneratorRegistry().require(GeneratorId.KOTLIN_SDK))
        .isInstanceOf(KotlinSdkGenerator.class);
  }
}
