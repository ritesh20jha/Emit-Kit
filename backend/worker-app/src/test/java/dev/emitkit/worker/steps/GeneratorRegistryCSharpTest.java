package dev.emitkit.worker.steps;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.gen.core.GeneratorId;
import dev.emitkit.gen.csharpsdk.CSharpSdkGenerator;
import org.junit.jupiter.api.Test;

class GeneratorRegistryCSharpTest {

  @Test
  void csharpGeneratorIsRegistered() {
    assertThat(new GeneratorRegistry().require(GeneratorId.CSHARP_SDK))
        .isInstanceOf(CSharpSdkGenerator.class);
  }
}
