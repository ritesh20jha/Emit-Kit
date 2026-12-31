package dev.emitkit.api.projects;

import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.common.flags.FeatureFlag;
import dev.emitkit.domain.FeatureFlags;
import dev.emitkit.domain.NotificationMuteRepository;
import dev.emitkit.domain.Project;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/**
 * Builds the API view of a project. Every endpoint that answers with a {@link ProjectDetail} goes
 * through here, so {@code emailMuted} is filled on each of them.
 *
 * <p>Public only so the controller slice tests in another package can mock it.
 */
@Component
public class ProjectDetailMapper {

  private final NotificationMuteRepository mutes;
  private final FeatureFlags featureFlags;

  public ProjectDetailMapper(NotificationMuteRepository mutes, FeatureFlags featureFlags) {
    this.mutes = mutes;
    this.featureFlags = featureFlags;
  }

  public ProjectDetail toDetail(Project project) {
    Long webhookId = project.getWebhookId();
    return new ProjectDetail(
        project.getId(),
        project.getOrgId(),
        project.getRepoFullName(),
        project.getSpecPath(),
        project.getDefaultBranch(),
        project.getOutputMode(),
        project.getOutputRepoFullName(),
        new WebhookStatus(webhookId != null, webhookId),
        project.getPrPreviews(),
        project.getCreatedAt(),
        emailMuted(project));
  }

  /**
   * True when the signed-in user has muted the project and the flag is on for its org. A token
   * principal is not an {@link EmitKitUser}, so it reads false rather than failing.
   */
  private boolean emailMuted(Project project) {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    if (authentication == null || !(authentication.getPrincipal() instanceof EmitKitUser user)) {
      return false;
    }
    return featureFlags.isEnabled(FeatureFlag.NOTIFICATIONS, project.getOrgId())
        && mutes.existsByUserIdAndProjectId(user.userId(), project.getId());
  }
}
