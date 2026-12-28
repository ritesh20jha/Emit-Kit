package dev.emitkit.api.notifications;

import dev.emitkit.api.access.OrgAccessService;
import dev.emitkit.api.access.Permission;
import dev.emitkit.api.access.ProjectAccess;
import dev.emitkit.api.flags.RequiresFlag;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.flags.FeatureFlag;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The signed-in user's email mutes of a project. Behind {@code NOTIFICATIONS}, which is checked for
 * the project's organization. Needs {@code RUN_VIEW} on the project. A mute belongs to a user, so
 * an API token, which has no user, is refused.
 */
@RestController
@RequestMapping("/api/v1/me/notification-mutes/{projectId}")
@RequiresFlag(FeatureFlag.NOTIFICATIONS)
@Tag(name = "Notifications", description = "Channels that notifications are delivered to.")
public class NotificationMuteController {

  private final ProjectAccess projectAccess;
  private final NotificationMuteService mutes;

  public NotificationMuteController(ProjectAccess projectAccess, NotificationMuteService mutes) {
    this.projectAccess = projectAccess;
    this.mutes = mutes;
  }

  @PutMapping
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(summary = "Mute the email notifications of a project for the signed-in user")
  public void mute(@PathVariable("projectId") String projectId) {
    projectAccess.require(projectId, Permission.RUN_VIEW);
    mutes.mute(signedInUserId(), projectId);
  }

  @DeleteMapping
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(summary = "Unmute the email notifications of a project for the signed-in user")
  public void unmute(@PathVariable("projectId") String projectId) {
    projectAccess.require(projectId, Permission.RUN_VIEW);
    mutes.unmute(signedInUserId(), projectId);
  }

  private static String signedInUserId() {
    String userId = OrgAccessService.currentUserIdOrNull();
    if (userId == null) {
      throw new AppException(ErrorCode.FORBIDDEN, "mutes belong to a signed-in user");
    }
    return userId;
  }
}
