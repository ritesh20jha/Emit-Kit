package dev.emitkit.worker.notify;

import dev.emitkit.common.events.ApprovalRequested;
import dev.emitkit.common.events.DomainEvent;
import dev.emitkit.common.events.InviteCreated;
import dev.emitkit.common.events.PrOpened;
import dev.emitkit.common.events.PublishFinished;
import dev.emitkit.common.events.ReleaseTagged;
import dev.emitkit.common.events.RunFinished;
import dev.emitkit.common.events.TestNotification;
import dev.emitkit.domain.NotificationEvent;
import dev.emitkit.domain.NotificationRuleRepository;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * Maps a domain event to the notification event that rules match, and finds the enabled channels a
 * rule routes it to. The mapping is fixed by v2 section 7.
 */
@Component
class RuleMatcher {

  private final NotificationRuleRepository rules;

  RuleMatcher(NotificationRuleRepository rules) {
    this.rules = rules;
  }

  /**
   * The notification event that rules match for {@code event}, or empty when no rule can match it:
   * a cancelled run, an invite (which goes to its direct handler) or a test (which names its
   * channel).
   */
  Optional<NotificationEvent> notificationEventFor(DomainEvent event) {
    return switch (event) {
      case RunFinished run ->
          switch (run.status()) {
            case "SUCCESS" -> Optional.of(NotificationEvent.RUN_SUCCEEDED);
            case "FAILED" -> Optional.of(NotificationEvent.RUN_FAILED);
            default -> Optional.empty(); // CANCELLED, and any status no rule names
          };
      case ApprovalRequested e -> Optional.of(NotificationEvent.APPROVAL_REQUIRED);
      case PrOpened e -> Optional.of(NotificationEvent.PR_OPENED);
      case ReleaseTagged e -> Optional.of(NotificationEvent.RELEASE_TAGGED);
      case PublishFinished e ->
          switch (e.status()) {
            case "SUCCEEDED" -> Optional.of(NotificationEvent.PUBLISH_SUCCEEDED);
            case "FAILED" -> Optional.of(NotificationEvent.PUBLISH_FAILED);
            default -> Optional.empty();
          };
      case InviteCreated e -> Optional.empty();
      case TestNotification e -> Optional.empty();
    };
  }

  /**
   * The distinct ids of the enabled channels in {@code orgId} that a rule routes {@code event} to.
   * A null {@code projectId} matches only the all-projects rules.
   */
  List<String> enabledChannelIds(
      String orgId, NotificationEvent event, @Nullable String projectId) {
    return rules.findEnabledChannelIds(orgId, event, projectId);
  }
}
