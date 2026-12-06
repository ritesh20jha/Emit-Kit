package dev.emitkit.api.audit;

import dev.emitkit.api.access.OrgAccessService;
import dev.emitkit.api.access.Permission;
import dev.emitkit.api.common.Page;
import dev.emitkit.api.flags.RequiresFlag;
import dev.emitkit.common.flags.FeatureFlag;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The audit log of an organization. Admins only, while the audit log flag is on. */
@RestController
@RequiresFlag(FeatureFlag.AUDIT_LOG)
@Tag(name = "Audit", description = "The organization's audit log. Admins only.")
public class AuditController {

  private final AuditQueryService audit;
  private final OrgAccessService orgAccess;

  public AuditController(AuditQueryService audit, OrgAccessService orgAccess) {
    this.audit = audit;
    this.orgAccess = orgAccess;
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
}
