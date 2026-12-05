package dev.emitkit.api.audit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class AuditMetadataTest {

  private final JsonMapper objectMapper = JsonMapper.builder().build();

  @Test
  void configUpdate_recordsFieldNamesNotValues() throws Exception {
    Map<String, Object> before =
        Map.of("languages", List.of("typescript"), "aiKey", "sk-old-value");
    Map<String, Object> after =
        Map.of("languages", List.of("typescript", "python"), "aiKey", "sk-new-value");

    assertThat(AuditMetadata.changedFields(before, after)).containsExactly("aiKey", "languages");
    String json =
        objectMapper.writeValueAsString(
            AuditMetadata.changed(AuditMetadata.changedFields(before, after)));
    assertThat(json)
        .doesNotContain("sk-old-value")
        .doesNotContain("sk-new-value")
        .doesNotContain("typescript");
  }

  @Test
  void changedFields_unionOfKeysSortedAndIgnoresEqualValues() {
    Map<String, Object> before = new HashMap<>();
    before.put("zeta", 1);
    before.put("same", "kept");
    before.put("onlyBefore", "gone");
    before.put("nullBefore", null);
    Map<String, Object> after = new HashMap<>();
    after.put("zeta", 2);
    after.put("same", "kept");
    after.put("onlyAfter", "new");
    after.put("nullBefore", null);
    after.put("alpha", "added");

    assertThat(AuditMetadata.changedFields(before, after))
        .containsExactly("alpha", "onlyAfter", "onlyBefore", "zeta");
  }

  @Test
  void changedFields_keyPresentOnOneSideWithNullValueCountsAsChanged() {
    Map<String, Object> before = Map.of();
    Map<String, Object> after = new HashMap<>();
    after.put("aiKey", null);

    assertThat(AuditMetadata.changedFields(before, after)).containsExactly("aiKey");
  }

  @Test
  void changedFields_noChanges_isEmpty() {
    assertThat(AuditMetadata.changedFields(Map.of("a", 1), Map.of("a", 1))).isEmpty();
  }

  @Test
  void changed_wrapsNamesUnderChangedFields() {
    assertThat(AuditMetadata.changed(List.of("a", "b")))
        .isEqualTo(Map.of("changedFields", List.of("a", "b")));
  }
}
