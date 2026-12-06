package dev.emitkit.api.audit;

import java.io.IOException;
import java.io.Writer;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes audit rows as RFC 4180 CSV with CRLF line endings. A cell whose first character could
 * start a spreadsheet formula gets a leading apostrophe before it is quoted, so the spreadsheet
 * shows it as text. Client-controlled cells such as {@code ip} and {@code user_agent} get the same
 * treatment.
 */
final class AuditCsvWriter {

  private static final String HEADER =
      "id,created_at,actor_type,actor_id,action,target_type,target_id,metadata,ip,user_agent";
  private static final String NEWLINE = "\r\n";
  private static final String FORMULA_PREFIXES = "=+-@\t\r";
  private static final String QUOTE_TRIGGERS = ",\"\r\n";

  private final Writer out;
  private final JsonMapper json;

  AuditCsvWriter(Writer out, JsonMapper json) {
    this.out = out;
    this.json = json;
  }

  void writeHeader() throws IOException {
    out.write(HEADER);
    out.write(NEWLINE);
  }

  void writeRow(AuditEventView row) throws IOException {
    String[] cells = {
      row.id(),
      row.createdAt().toString(),
      row.actorType().name(),
      row.actorId(),
      row.action(),
      row.targetType(),
      row.targetId(),
      json.writeValueAsString(row.metadata()),
      row.ip(),
      row.userAgent()
    };
    for (int i = 0; i < cells.length; i++) {
      if (i > 0) {
        out.write(',');
      }
      out.write(cell(cells[i]));
    }
    out.write(NEWLINE);
  }

  /** The field text for one cell: empty when null, formula-guarded, then quoted when needed. */
  static String cell(@Nullable String value) {
    if (value == null || value.isEmpty()) {
      return "";
    }
    String text = FORMULA_PREFIXES.indexOf(value.charAt(0)) >= 0 ? "'" + value : value;
    boolean quote = text.chars().anyMatch(c -> QUOTE_TRIGGERS.indexOf(c) >= 0);
    return quote ? "\"" + text.replace("\"", "\"\"") + "\"" : text;
  }
}
