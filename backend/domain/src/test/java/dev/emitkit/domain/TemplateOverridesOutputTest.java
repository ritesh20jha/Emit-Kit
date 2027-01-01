package dev.emitkit.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class TemplateOverridesOutputTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Test
  void roundTripsThroughJson() {
    var out =
        new TemplateOverridesOutput(
            List.of(
                new TemplateOverrideSummary(
                    "typescript-sdk",
                    "client.ts",
                    ".emitkit/templates/typescript-sdk/client.ts.mustache",
                    0,
                    true)),
            List.of(
                new TemplateFinding(
                    "template-contract-outdated",
                    "WARNING",
                    ".emitkit/templates/typescript-sdk/client.ts.mustache",
                    null,
                    "template declares no emitkit-contract version; generator typescript-sdk is at contract 1")));

    assertThat(JSON.readValue(JSON.writeValueAsString(out), TemplateOverridesOutput.class))
        .isEqualTo(out);
  }

  @Test
  void emptyRecordRoundTrips() {
    var out = new TemplateOverridesOutput(List.of(), List.of());

    assertThat(JSON.readValue(JSON.writeValueAsString(out), TemplateOverridesOutput.class))
        .isEqualTo(out);
  }
}
