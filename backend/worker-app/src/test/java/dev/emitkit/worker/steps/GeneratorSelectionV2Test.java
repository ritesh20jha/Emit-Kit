package dev.emitkit.worker.steps;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.domain.OutputKind;
import dev.emitkit.gen.core.GeneratorId;
import java.util.List;
import org.junit.jupiter.api.Test;

class GeneratorSelectionV2Test {

  @Test
  void goLanguage_selectsGoSdk() {
    assertThat(GeneratorSelection.select(List.of(OutputKind.SDK), List.of("go")))
        .containsExactlyInAnyOrder(GeneratorId.GO_SDK, GeneratorId.WORKFLOWS);
  }

  @Test
  void postmanAndDocsSite_mapToOwnIds() {
    assertThat(
            GeneratorSelection.select(List.of(OutputKind.POSTMAN, OutputKind.DOCS_SITE), List.of()))
        .containsExactlyInAnyOrder(GeneratorId.POSTMAN, GeneratorId.DOCS_SITE);
  }

  @Test
  void require_unregisteredGenerator_failsWithGeneratorError() {
    var registry = new GeneratorRegistry(List.of());
    assertThatThrownBy(() -> registry.require(GeneratorId.GO_SDK))
        .isInstanceOfSatisfying(
            AppException.class,
            e -> {
              assertThat(e.code()).isEqualTo(ErrorCode.GENERATOR_ERROR);
              assertThat(e).hasMessage("no generator is registered for GO_SDK");
            });
  }
}
