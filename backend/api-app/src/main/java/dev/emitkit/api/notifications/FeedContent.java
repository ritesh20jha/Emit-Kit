package dev.emitkit.api.notifications;

import dev.emitkit.api.access.Permission;
import dev.emitkit.api.access.RolePermissions;
import dev.emitkit.common.events.ApprovalRequested;
import dev.emitkit.common.events.DomainEvent;
import dev.emitkit.common.events.InviteCreated;
import dev.emitkit.common.events.PrOpened;
import dev.emitkit.common.events.PublishFinished;
import dev.emitkit.common.events.ReleaseTagged;
import dev.emitkit.common.events.RunFinished;
import dev.emitkit.common.events.TestNotification;
import dev.emitkit.domain.NotificationEvent;
import dev.emitkit.domain.Role;
import java.util.Optional;

/**
 * Maps a domain event to the feed row it produces: the feed event, the title, the body, the link
 * and who in the organization receives it (v2 section 7). Pure, so the mapping is tested without a
 * broker.
 *
 * @param event the feed event, stored in {@code notifications.event}
 * @param title at most 200 characters
 * @param body at most 1000 characters
 * @param link an app-relative path that starts with {@code /}
 * @param audience who receives the row
 */
record FeedContent(
    NotificationEvent event, String title, String body, String link, Audience audience) {

  static final int TITLE_MAX = 200;
  static final int BODY_MAX = 1000;

  /** Who in the organization receives a row. */
  enum Audience {
    /** Every member whose role holds {@link Permission#RUN_VIEW}. */
    RUN_VIEWERS,
    /** Organization admins only. */
    ADMINS;

    boolean admits(Role role) {
      return this == ADMINS
          ? role == Role.ADMIN
          : RolePermissions.of(role).contains(Permission.RUN_VIEW);
    }
  }

  /**
   * The feed content for an event, or empty when the event has no feed row: a cancelled run, an
   * invite, a test notification, or a status this mapping does not know.
   */
  static Optional<FeedContent> of(DomainEvent event) {
    return switch (event) {
      case RunFinished e -> runFinished(e);
      case PrOpened e ->
          Optional.of(
              new FeedContent(
                  NotificationEvent.PR_OPENED,
                  cut("Pull request opened: " + e.repoFullName(), TITLE_MAX),
                  cut("PR #" + e.prNumber(), BODY_MAX),
                  "/runs/" + e.runId(),
                  Audience.RUN_VIEWERS));
      case ReleaseTagged e ->
          Optional.of(
              new FeedContent(
                  NotificationEvent.RELEASE_TAGGED,
                  cut("Release tagged: " + e.repoFullName(), TITLE_MAX),
                  cut(e.tag(), BODY_MAX),
                  "/projects/" + e.projectId() + "/versions",
                  Audience.RUN_VIEWERS));
      case ApprovalRequested e ->
          Optional.of(
              new FeedContent(
                  NotificationEvent.APPROVAL_REQUIRED,
                  cut("Approval required: " + e.repoFullName(), TITLE_MAX),
                  cut(e.breakingChangeCount() + " breaking changes", BODY_MAX),
                  "/runs/" + e.runId(),
                  Audience.ADMINS));
      case PublishFinished e -> publishFinished(e);
      case InviteCreated e -> Optional.empty();
      case TestNotification e -> Optional.empty();
    };
  }

  private static Optional<FeedContent> runFinished(RunFinished e) {
    String label =
        switch (e.status()) {
          case "SUCCESS" -> "Run succeeded";
          case "FAILED" -> "Run failed";
          default -> null;
        };
    if (label == null) {
      return Optional.empty();
    }
    NotificationEvent event =
        e.status().equals("SUCCESS")
            ? NotificationEvent.RUN_SUCCEEDED
            : NotificationEvent.RUN_FAILED;
    String body = e.version() != null ? "v" + e.version() : e.trigger();
    return Optional.of(
        new FeedContent(
            event,
            cut(label + ": " + e.repoFullName(), TITLE_MAX),
            cut(body, BODY_MAX),
            "/runs/" + e.runId(),
            Audience.RUN_VIEWERS));
  }

  private static Optional<FeedContent> publishFinished(PublishFinished e) {
    NotificationEvent event;
    String label;
    switch (e.status()) {
      case "SUCCEEDED" -> {
        event = NotificationEvent.PUBLISH_SUCCEEDED;
        label = "Publish succeeded";
      }
      case "FAILED" -> {
        event = NotificationEvent.PUBLISH_FAILED;
        label = "Publish failed";
      }
      default -> {
        return Optional.empty();
      }
    }
    return Optional.of(
        new FeedContent(
            event,
            cut(label + ": " + e.registry(), TITLE_MAX),
            cut(e.registry() + " " + e.status(), BODY_MAX),
            "/projects/" + e.projectId() + "/versions",
            Audience.RUN_VIEWERS));
  }

  /** Cuts to at most {@code max} code points, the unit Postgres varchar lengths count in. */
  static String cut(String value, int max) {
    if (value.codePointCount(0, value.length()) <= max) {
      return value;
    }
    return value.substring(0, value.offsetByCodePoints(0, max));
  }
}
