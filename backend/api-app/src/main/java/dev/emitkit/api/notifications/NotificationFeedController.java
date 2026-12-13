package dev.emitkit.api.notifications;

import dev.emitkit.api.auth.CurrentUser;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.api.notifications.FeedMessages.FeedFrame;
import dev.emitkit.api.notifications.FeedMessages.MarkReadRequest;
import dev.emitkit.api.notifications.FeedMessages.MarkReadResponse;
import dev.emitkit.api.notifications.FeedMessages.NotificationItem;
import dev.emitkit.api.notifications.FeedMessages.NotificationPage;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * The signed-in user's in-app notification feed. Every endpoint answers NOT_FOUND while the feed is
 * off for all of the caller's organizations (see {@link FeedAccess}).
 */
@RestController
@RequestMapping("/api/v1/me/notifications")
@Tag(name = "Notification feed", description = "The signed-in user's in-app notification feed.")
public class NotificationFeedController {

  private static final Logger LOG = LoggerFactory.getLogger(NotificationFeedController.class);

  static final int DEFAULT_LIMIT = 20;
  static final int MAX_IDS = 100;

  private final FeedAccess access;
  private final NotificationFeedService feed;
  private final StringRedisTemplate redis;
  private final FeedStreamService stream;

  public NotificationFeedController(
      FeedAccess access,
      NotificationFeedService feed,
      StringRedisTemplate redis,
      FeedStreamService stream) {
    this.access = access;
    this.feed = feed;
    this.redis = redis;
    this.stream = stream;
  }

  @GetMapping
  @Operation(
      summary = "List the signed-in user's notifications, newest first",
      description =
          "Pages with an opaque cursor. Pass nextCursor back as cursor for the next page;"
              + " nextCursor is null on the last page. unreadCount counts the caller's unread"
              + " rows across every organization. limit defaults to 20 and is clamped to 50.")
  public NotificationPage listNotifications(
      @RequestParam(name = "cursor", required = false) @Nullable String cursor,
      @RequestParam(name = "limit", required = false) @Nullable Integer limit,
      @CurrentUser EmitKitUser user) {
    access.require(user.userId());
    NotificationFeedService.Page page =
        feed.page(user.userId(), cursor, limit == null ? DEFAULT_LIMIT : limit);
    List<NotificationItem> items = page.items().stream().map(NotificationItem::of).toList();
    return new NotificationPage(items, page.nextCursor(), feed.unreadCount(user.userId()));
  }

  @PostMapping("/read")
  @Operation(
      summary = "Mark notifications read, by id or all of them",
      description =
          "Send exactly one of ids (at most 100 row ids) or all set to true. Ids that are not"
              + " the caller's are ignored. Returns the caller's unread count after the change.")
  public MarkReadResponse markNotificationsRead(
      @RequestBody MarkReadRequest request, @CurrentUser EmitKitUser user) {
    access.require(user.userId());
    validate(request);
    String userId = user.userId();
    long unread =
        request.ids() == null ? feed.markAllRead(userId) : feed.markRead(userId, request.ids());
    publishChanged(userId);
    return new MarkReadResponse(unread);
  }

  @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  @ApiResponse(
      responseCode = "200",
      description =
          "The feed state as server-sent events. Each feed event's data is a FeedFrame JSON"
              + " object. A heartbeat comment arrives while the feed is idle.",
      content =
          @Content(
              mediaType = MediaType.TEXT_EVENT_STREAM_VALUE,
              schema = @Schema(implementation = FeedFrame.class)))
  @Operation(
      summary = "Stream the signed-in user's feed state as server-sent events",
      description =
          "One `feed` event on connect, then one per change to the caller's feed. Each event's"
              + " id is its seq, which rises across reconnects. The stream closes after 30"
              + " minutes, and the client should reconnect.")
  public SseEmitter streamFeed(@CurrentUser EmitKitUser user) {
    access.require(user.userId());
    return stream.stream(user.userId());
  }

  /** Exactly one of {@code ids} and {@code all}; {@code all} must be true; at most 100 ids. */
  private static void validate(MarkReadRequest request) {
    boolean hasIds = request.ids() != null;
    boolean hasAll = request.all() != null;
    if (hasIds == hasAll) {
      throw invalid("send exactly one of ids or all");
    }
    if (hasAll && !request.all()) {
      throw invalid("all must be true");
    }
    if (hasIds && request.ids().size() > MAX_IDS) {
      throw invalid("at most " + MAX_IDS + " ids");
    }
    if (hasIds && request.ids().stream().anyMatch(Objects::isNull)) {
      throw invalid("ids must not contain null");
    }
  }

  private static AppException invalid(String detail) {
    return new AppException(ErrorCode.VALIDATION_FAILED, detail);
  }

  /** A Redis outage costs the live update, not the mark-read, so it is logged and not rethrown. */
  private void publishChanged(String userId) {
    try {
      redis.convertAndSend(
          NotificationFeedConsumer.CHANNEL_PREFIX + userId, NotificationFeedConsumer.CHANGED);
    } catch (RuntimeException e) {
      LOG.warn("feed change not published, userId={}: {}", userId, e.toString());
    }
  }
}
