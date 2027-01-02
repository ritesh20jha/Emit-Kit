package dev.emitkit.worker.pipeline;

import static dev.emitkit.domain.StepName.FETCH_SPEC;
import static dev.emitkit.domain.StepName.RUN_GENERATORS;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class StepOutputsTest {

  @Test
  void withoutFetchSpec_isReturnedUnchanged() {
    String json = "{\"RUN_GENERATORS\": {\"x\": 1}}";
    assertThat(StepOutputs.withoutTemplateOverrides(json)).isSameAs(json);
  }

  @Test
  void fetchSpecAsPlainString_isReturnedUnchanged() {
    String json = "{\"FETCH_SPEC\": \"x\"}";
    assertThat(StepOutputs.withoutTemplateOverrides(json)).isSameAs(json);
  }

  @Test
  void nullFetchSpec_isReturnedUnchanged() {
    String json = "{\"FETCH_SPEC\": null}";
    assertThat(StepOutputs.withoutTemplateOverrides(json)).isSameAs(json);
  }

  @Test
  void fetchSpecWithoutOrWithEmptyOverrides_isReturnedUnchanged() {
    String none = "{\"FETCH_SPEC\": {\"commitSha\": \"s\"}}";
    String empty = "{\"FETCH_SPEC\": {\"commitSha\": \"s\", \"templateOverrides\": {}}}";
    assertThat(StepOutputs.withoutTemplateOverrides(none)).isSameAs(none);
    assertThat(StepOutputs.withoutTemplateOverrides(empty)).isSameAs(empty);
  }

  @Test
  void overridesAreEmptied_andTheRestIsKept() {
    String json =
        "{\"FETCH_SPEC\": {\"commitSha\": \"abc\", \"templateOverrides\": {\"a\": \"b\"}},"
            + " \"RUN_GENERATORS\": \"summary\"}";

    String result = StepOutputs.withoutTemplateOverrides(json);

    assertThat(StepOutputs.read(result, FETCH_SPEC, Map.class))
        .hasValue(Map.of("commitSha", "abc", "templateOverrides", Map.of()));
    assertThat(StepOutputs.read(result, RUN_GENERATORS, String.class)).hasValue("summary");
  }
}
