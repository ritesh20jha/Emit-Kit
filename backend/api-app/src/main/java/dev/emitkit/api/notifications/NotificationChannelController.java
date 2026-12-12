package dev.emitkit.api.notifications;

import dev.emitkit.api.access.OrgAccessService;
import dev.emitkit.api.access.Permission;
import dev.emitkit.api.auth.CurrentUser;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.api.flags.RequiresFlag;
import dev.emitkit.common.flags.FeatureFlag;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Notification channels of an organization: where notifications are delivered. Behind {@code
 * NOTIFICATIONS}, and {@code MEMBER_ROLE_EDIT} (ADMIN only). A response never carries a webhook URL
 * in full.
 */
@RestController
@RequestMapping("/api/v1/orgs/{orgId}/notification-channels")
@RequiresFlag(FeatureFlag.NOTIFICATIONS)
@Tag(name = "Notifications", description = "Channels that notifications are delivered to.")
public class NotificationChannelController {

  private final OrgAccessService orgAccess;
  private final NotificationChannelService channels;

  public NotificationChannelController(
      OrgAccessService orgAccess, NotificationChannelService channels) {
    this.orgAccess = orgAccess;
    this.channels = channels;
  }

  @GetMapping
  @Operation(summary = "List the notification channels of an organization, oldest first")
  public List<ChannelResponse> listChannels(@PathVariable("orgId") String orgId) {
    orgAccess.require(orgId, Permission.MEMBER_ROLE_EDIT);
    return channels.list(orgId);
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(summary = "Create a notification channel; its target is stored encrypted")
  public ChannelResponse createChannel(
      @PathVariable("orgId") String orgId,
      @Valid @RequestBody ChannelRequest request,
      @CurrentUser EmitKitUser user) {
    orgAccess.require(orgId, Permission.MEMBER_ROLE_EDIT);
    return channels.create(orgId, request, user.userId());
  }

  @PatchMapping("/{cid}")
  @Operation(summary = "Update a notification channel; absent fields are unchanged")
  public ChannelResponse updateChannel(
      @PathVariable("orgId") String orgId,
      @PathVariable("cid") String cid,
      @Valid @RequestBody ChannelPatchRequest request) {
    orgAccess.require(orgId, Permission.MEMBER_ROLE_EDIT);
    return channels.update(orgId, cid, request);
  }

  @DeleteMapping("/{cid}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(summary = "Delete a notification channel and its rules")
  public void deleteChannel(@PathVariable("orgId") String orgId, @PathVariable("cid") String cid) {
    orgAccess.require(orgId, Permission.MEMBER_ROLE_EDIT);
    channels.delete(orgId, cid);
  }

  @PostMapping("/{cid}/test")
  @ResponseStatus(HttpStatus.ACCEPTED)
  @Operation(summary = "Queue a test notification to the channel, even when it is disabled")
  public Map<String, String> sendTest(
      @PathVariable("orgId") String orgId,
      @PathVariable("cid") String cid,
      @CurrentUser EmitKitUser user) {
    orgAccess.require(orgId, Permission.MEMBER_ROLE_EDIT);
    channels.sendTest(orgId, cid, user.userId());
    return Map.of("status", "queued");
  }
}
