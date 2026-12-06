package dev.emitkit.common.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class GenerationJobTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** A job published before the source id existed must still be read during a rolling deploy. */
  @Test
  void twoFieldJson_deserializesWithNullSpecSourceId() {
    GenerationJob job = JSON.readValue("{\"runId\":\"r1\",\"attempt\":0}", GenerationJob.class);

    assertThat(job).isEqualTo(new GenerationJob("r1", 0, null));
  }

  @Test
  void threeFieldJob_roundTripsThroughJson() {
    GenerationJob job = new GenerationJob("r1", 2, "01HZSOURCE0000000000000000");

    String json = JSON.writeValueAsString(job);

    assertThat(JSON.readValue(json, GenerationJob.class)).isEqualTo(job);
  }
}
