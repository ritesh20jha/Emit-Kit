package dev.emitkit.api.audit;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.domain.AuditActorType;
import java.io.IOException;
import java.io.StringWriter;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class AuditCsvWriterTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Instant AT = Instant.parse("2026-12-01T10:00:00Z");
  private static final String HEADER =
      "id,created_at,actor_type,actor_id,action,target_type,target_id,metadata,ip,user_agent";
  private static final String CRLF = "\r\n";
  private static final String ROW_START = "a1,2026-12-01T10:00:00Z,USER,alice,run.trigger,run,";
  private static final String ROW_END = ",{},203.0.113.7,agent/1";

  @Test
  void header_isExactColumnList() throws Exception {
    assertThat(csv()).isEqualTo(HEADER + CRLF);
  }

  @Test
  void crlfLineEndings() throws Exception {
    String out = csv(row("RUN-1"));

    assertThat(out).isEqualTo(HEADER + CRLF + ROW_START + "RUN-1" + ROW_END + CRLF);
    assertThat(out.replace(CRLF, "")).doesNotContain("\n").doesNotContain("\r");
  }

  @Test
  void cellWithComma_quoted() throws Exception {
    assertTargetCell("RUN,1", "\"RUN,1\"");
  }

  @Test
  void cellWithQuote_doubledAndQuoted() throws Exception {
    assertTargetCell("say \"hi\"", "\"say \"\"hi\"\"\"");
  }

  @Test
  void cellWithNewline_quoted() throws Exception {
    assertTargetCell("line1\nline2", "\"line1\nline2\"");
  }

  @Test
  void formulaPrefixes_getApostrophe() throws Exception {
    assertTargetCell("=HYPERLINK(1)", "'=HYPERLINK(1)");
    assertTargetCell("+1", "'+1");
    assertTargetCell("-1", "'-1");
    assertTargetCell("@x", "'@x");
  }

  @Test
  void tabAndCrPrefixes_getApostrophe() throws Exception {
    assertTargetCell("\tx", "'\tx");
    assertTargetCell("\rx", "\"'\rx\"");
  }

  @Test
  void formulaPrefix_appliedBeforeQuoting() throws Exception {
    assertTargetCell("=a,b", "\"'=a,b\"");
  }

  @Test
  void plainCell_unchanged() throws Exception {
    assertTargetCell("RUN-1", "RUN-1");
    assertTargetCell("a=b", "a=b");
  }

  @Test
  void nullCell_isEmptyField() throws Exception {
    assertTargetCell(null, "");
  }

  @Test
  void clientControlledColumns_areGuarded() throws Exception {
    AuditEventView row =
        new AuditEventView(
            "a1",
            AT,
            AuditActorType.USER,
            "alice",
            "run.trigger",
            "run",
            "RUN-1",
            Map.of(),
            "+1.2.3.4",
            "@evil");

    assertThat(csv(row)).isEqualTo(HEADER + CRLF + ROW_START + "RUN-1,{},'+1.2.3.4,'@evil" + CRLF);
  }

  @Test
  void metadata_writtenAsQuotedJsonText() throws Exception {
    AuditEventView row =
        new AuditEventView(
            "a1",
            AT,
            AuditActorType.USER,
            "alice",
            "run.trigger",
            "run",
            "RUN-1",
            Map.of("k", "x,y"),
            "203.0.113.7",
            "agent/1");

    assertThat(csv(row))
        .isEqualTo(
            HEADER
                + CRLF
                + ROW_START
                + "RUN-1,\"{\"\"k\"\":\"\"x,y\"\"}\",203.0.113.7,agent/1"
                + CRLF);
  }

  /** Writes one row whose target id is {@code targetId} and checks the cell it becomes. */
  private static void assertTargetCell(String targetId, String expectedCell) throws IOException {
    assertThat(csv(row(targetId)))
        .isEqualTo(HEADER + CRLF + ROW_START + expectedCell + ROW_END + CRLF);
  }

  private static AuditEventView row(String targetId) {
    return new AuditEventView(
        "a1",
        AT,
        AuditActorType.USER,
        "alice",
        "run.trigger",
        "run",
        targetId,
        Map.of(),
        "203.0.113.7",
        "agent/1");
  }

  private static String csv(AuditEventView... rows) throws IOException {
    StringWriter out = new StringWriter();
    AuditCsvWriter csv = new AuditCsvWriter(out, JSON);
    csv.writeHeader();
    for (AuditEventView row : rows) {
      csv.writeRow(row);
    }
    return out.toString();
  }
}
