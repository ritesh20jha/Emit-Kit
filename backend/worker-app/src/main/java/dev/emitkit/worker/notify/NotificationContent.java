package dev.emitkit.worker.notify;

import dev.emitkit.common.events.ApprovalRequested;
import dev.emitkit.common.events.DomainEvent;
import dev.emitkit.common.events.InviteCreated;
import dev.emitkit.common.events.PrOpened;
import dev.emitkit.common.events.PublishFinished;
import dev.emitkit.common.events.ReleaseTagged;
import dev.emitkit.common.events.RunFinished;
import dev.emitkit.common.events.TestNotification;

/**
 * Builds a channel notification's title, body and link from its event. The wording follows the feed
 * in the API. Links point at the web app, so the base is {@code emitkit.web.base-url}.
 */
final class NotificationContent {

  private NotificationContent() {}

  /**
   * The message for {@code event}.
   *
   * @throws IllegalArgumentException for an invite, which goes to its direct handler and never to a
   *     channel. The message does not quote the event.
   */
  static NotificationMessage of(DomainEvent event, String webBaseUrl) {
    String base = webBaseUrl.replaceAll("/+$", "");
    return switch (event) {
      case RunFinished e -> run(e, base);
      case ApprovalRequested e ->
          new NotificationMessage(
              "Approval required: " + e.repoFullName(),
              e.breakingChangeCount() + " breaking changes",
              base + "/runs/" + e.runId(),
              e.orgId(),
              e.projectId());
      case PrOpened e ->
          new NotificationMessage(
              "Pull request opened: " + e.repoFullName(),
              "PR #" + e.prNumber(),
              e.prUrl(),
              e.orgId(),
              e.projectId());
      case ReleaseTagged e ->
          new NotificationMessage(
              "Release tagged: " + e.repoFullName(),
              e.tag(),
              versions(base, e.projectId()),
              e.orgId(),
              e.projectId());
      case PublishFinished e -> publish(e, base);
      case TestNotification e ->
          new NotificationMessage(
              "Test notification",
              "This is a test notification from EmitKit.",
              null,
              e.orgId(),
              null);
      case InviteCreated e ->
          throw new IllegalArgumentException("InviteCreated has no channel notification content");
    };
  }

  private static NotificationMessage run(RunFinished e, String base) {
    String label =
        switch (e.status()) {
          case "SUCCESS" -> "Run succeeded";
          case "FAILED" -> "Run failed";
          default -> "Run finished";
        };
    String body = e.version() != null ? "v" + e.version() : e.trigger();
    return new NotificationMessage(
        label + ": " + e.repoFullName(),
        body,
        base + "/runs/" + e.runId(),
        e.orgId(),
        e.projectId());
  }

  private static NotificationMessage publish(PublishFinished e, String base) {
    String label =
        switch (e.status()) {
          case "SUCCEEDED" -> "Publish succeeded";
          case "FAILED" -> "Publish failed";
          default -> "Publish finished";
        };
    return new NotificationMessage(
        label + ": " + e.registry(),
        e.registry() + " " + e.status(),
        versions(base, e.projectId()),
        e.orgId(),
        e.projectId());
  }

  private static String versions(String base, String projectId) {
    return base + "/projects/" + projectId + "/versions";
  }
}
