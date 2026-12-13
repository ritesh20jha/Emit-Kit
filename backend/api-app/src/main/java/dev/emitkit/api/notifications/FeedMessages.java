package dev.emitkit.api.notifications;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import dev.emitkit.domain.Notification;
import dev.emitkit.domain.NotificationEvent;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** The JSON shapes of the in-app feed API and its live stream. */
public final class FeedMessages {

  private FeedMessages() {}

  /**
   * One feed row.
   *
   * @param id the row's ULID
   * @param event the kind of event, one of the seven {@link NotificationEvent} values
   * @param title the headline, at most 200 characters
   * @param body the detail line, at most 1000 characters
   * @param link an app-relative path that starts with {@code /}
   * @param readAt when the user read the row, or null while it is unread
   * @param createdAt when the row was written
   */
  public record NotificationItem(
      @Schema(requiredMode = REQUIRED) String id,
      @Schema(requiredMode = REQUIRED) NotificationEvent event,
      @Schema(requiredMode = REQUIRED) String title,
      @Schema(requiredMode = REQUIRED) String body,
      @Schema(requiredMode = REQUIRED) String link,
      @Schema(
              requiredMode = REQUIRED,
              types = {"string", "null"})
          @Nullable Instant readAt,
      @Schema(requiredMode = REQUIRED) Instant createdAt) {

    static NotificationItem of(Notification row) {
      return new NotificationItem(
          row.getId(),
          row.getEvent(),
          row.getTitle(),
          row.getBody(),
          row.getLink(),
          row.getReadAt(),
          row.getCreatedAt());
    }
  }

  /**
   * One page of the feed.
   *
   * @param items the rows, newest first
   * @param nextCursor the cursor of the next page, or null on the last page
   * @param unreadCount the caller's unread rows across every organization
   */
  public record NotificationPage(
      @Schema(requiredMode = REQUIRED) List<NotificationItem> items,
      @Schema(
              requiredMode = REQUIRED,
              types = {"string", "null"})
          @Nullable String nextCursor,
      @Schema(requiredMode = REQUIRED) long unreadCount) {}

  /**
   * Marks rows read. Send exactly one of {@code ids} (at most 100) or {@code all} set to true.
   *
   * @param ids the rows to mark read, or null for the {@code all} form
   * @param all true to mark every unread row read, or null for the {@code ids} form
   */
  public record MarkReadRequest(
      @Schema(types = {"array", "null"}) @Nullable List<String> ids,
      @Schema(types = {"boolean", "null"}) @Nullable Boolean all) {}

  /**
   * The result of a mark-read.
   *
   * @param unreadCount the caller's unread rows after the change
   */
  public record MarkReadResponse(@Schema(requiredMode = REQUIRED) long unreadCount) {}

  /**
   * One frame of the live stream: the unread count and the newest row, for the caller.
   *
   * @param seq the frame's sequence number, rising across reconnects
   * @param unreadCount the caller's unread rows across every organization
   * @param latest the caller's newest row, or null when the caller has none
   */
  public record FeedFrame(
      @Schema(requiredMode = REQUIRED) long seq,
      @Schema(requiredMode = REQUIRED) long unreadCount,
      @Schema(
              requiredMode = REQUIRED,
              types = {"object", "null"})
          @Nullable NotificationItem latest) {}
}
