package dev.emitkit.api.notifications;

import dev.emitkit.api.access.OrgAccessService;
import dev.emitkit.api.access.Permission;
import dev.emitkit.api.flags.RequiresFlag;
import dev.emitkit.common.flags.FeatureFlag;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The event-to-channel rules of an organization. Behind {@code NOTIFICATIONS}, and {@code
 * MEMBER_ROLE_EDIT} (ADMIN only). The body and the answer are bare arrays of {@link RuleDto}.
 */
@RestController
@RequestMapping("/api/v1/orgs/{orgId}/notification-rules")
@RequiresFlag(FeatureFlag.NOTIFICATIONS)
@Tag(name = "Notifications", description = "Channels that notifications are delivered to.")
public class NotificationRuleController {

  private final OrgAccessService orgAccess;
  private final NotificationRuleService rules;

  public NotificationRuleController(OrgAccessService orgAccess, NotificationRuleService rules) {
    this.orgAccess = orgAccess;
    this.rules = rules;
  }

  @GetMapping
  @Operation(summary = "List the notification rules of an organization")
  public List<RuleDto> listRules(@PathVariable("orgId") String orgId) {
    orgAccess.require(orgId, Permission.MEMBER_ROLE_EDIT);
    return rules.list(orgId);
  }

  @PutMapping
  @Operation(summary = "Replace every notification rule of an organization in one transaction")
  public List<RuleDto> replaceRules(
      @PathVariable("orgId") String orgId, @RequestBody List<RuleDto> request) {
    orgAccess.require(orgId, Permission.MEMBER_ROLE_EDIT);
    return rules.replaceAll(orgId, request);
  }
}
