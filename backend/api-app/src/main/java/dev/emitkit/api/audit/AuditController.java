package dev.emitkit.api.audit;

import dev.emitkit.api.access.OrgAccessService;
import dev.emitkit.api.access.Permission;
import dev.emitkit.api.common.Page;
import dev.emitkit.api.flags.RequiresFlag;
import dev.emitkit.common.flags.FeatureFlag;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import tools.jackson.databind.json.JsonMapper;

/** The audit log of an organization. Admins only, while the audit log flag is on. */
@RestController
@RequiresFlag(FeatureFlag.AUDIT_LOG)
@Tag(name = "Audit", description = "The organization's audit log. Admins only.")
public class AuditController {

  private static final int CSV_BATCH_SIZE = 500;
  private static final String CSV_CONTENT_TYPE = "text/csv; charset=utf-8";

  private final AuditQueryService audit;
  private final OrgAccessService orgAccess;
  private final JsonMapper json;

  public AuditController(AuditQueryService audit, OrgAccessService orgAccess, JsonMapper json) {
    this.audit = audit;
    this.orgAccess = orgAccess;
    this.json = json;
  }

  @GetMapping("/api/v1/orgs/{orgId}/audit")
  @Operation(summary = "List the audit rows of an organization, newest first, one page at a time")
  public Page<AuditEventView> listAudit(
      @PathVariable("orgId") String orgId,
      @RequestParam(name = "actor", required = false) @Nullable String actor,
      @RequestParam(name = "action", required = false) @Nullable String action,
      @RequestParam(name = "targetType", required = false) @Nullable String targetType,
      @RequestParam(name = "targetId", required = false) @Nullable String targetId,
      @RequestParam(name = "from", required = false) @Nullable String from,
      @RequestParam(name = "to", required = false) @Nullable String to,
      @RequestParam(name = "cursor", required = false) @Nullable String cursor,
      @RequestParam(name = "limit", required = false) @Nullable Integer limit) {
    orgAccess.require(orgId, Permission.AUDIT_VIEW);
    AuditQuery query = AuditQuery.of(actor, action, targetType, targetId, from, to);
    return audit.list(orgId, query, cursor, limit);
  }

  @GetMapping(value = "/api/v1/orgs/{orgId}/audit", params = "format=csv", produces = "text/csv")
  @ApiResponse(
      responseCode = "200",
      description = "A page of audit rows as JSON, or every matching row as CSV when format=csv",
      content =
          @Content(mediaType = "text/csv", schema = @Schema(type = "string", format = "binary")))
  @Operation(
      parameters =
          @Parameter(
              name = "format",
              in = ParameterIn.QUERY,
              required = false,
              description =
                  "Send csv to download every matching row as CSV instead of a page of JSON."
                      + " cursor and limit are ignored.",
              schema = @Schema(type = "string", allowableValues = "csv")))
  public ResponseEntity<StreamingResponseBody> exportAudit(
      @PathVariable("orgId") String orgId,
      @RequestParam(name = "actor", required = false) @Nullable String actor,
      @RequestParam(name = "action", required = false) @Nullable String action,
      @RequestParam(name = "targetType", required = false) @Nullable String targetType,
      @RequestParam(name = "targetId", required = false) @Nullable String targetId,
      @RequestParam(name = "from", required = false) @Nullable String from,
      @RequestParam(name = "to", required = false) @Nullable String to) {
    // Checked before the body streams, so a refused or invalid request is a problem response.
    orgAccess.require(orgId, Permission.AUDIT_VIEW);
    AuditQuery query = AuditQuery.of(actor, action, targetType, targetId, from, to);
    StreamingResponseBody body = out -> writeCsv(orgId, query, out);
    return ResponseEntity.ok()
        .header(HttpHeaders.CONTENT_TYPE, CSV_CONTENT_TYPE)
        .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"audit-" + orgId + ".csv\"")
        .body(body);
  }

  /** Writes the header and then every matching row, read in keyset batches. */
  private void writeCsv(String orgId, AuditQuery query, OutputStream out) throws IOException {
    // Once rows are written the status is committed, so a failure mid-export aborts the connection
    // (the client sees a failed download) rather than returning Problem Details.
    Writer writer = new OutputStreamWriter(out, StandardCharsets.UTF_8);
    AuditCsvWriter csv = new AuditCsvWriter(writer, json);
    csv.writeHeader();
    AuditCursor after = null;
    while (true) {
      List<AuditEventView> batch = audit.rows(orgId, query, after, CSV_BATCH_SIZE);
      for (AuditEventView row : batch) {
        csv.writeRow(row);
      }
      if (batch.size() < CSV_BATCH_SIZE) {
        break;
      }
      AuditEventView last = batch.getLast();
      after = new AuditCursor(last.createdAt(), last.id());
    }
    writer.flush();
  }
}
