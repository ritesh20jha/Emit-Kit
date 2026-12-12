package dev.emitkit.api.notifications;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.id.Ids;
import dev.emitkit.domain.Notification;
import dev.emitkit.domain.NotificationEvent;
import dev.emitkit.domain.NotificationRepository;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Store for the in-app feed: writes one row per user and source event, pages a user's rows, marks
 * them read and purges old ones. Every read and write is scoped to one user id.
 *
 * <p>A page cursor is {@code <epochMillis of the last row's created_at>_<row id>}. Rows are written
 * with millisecond precision, so the cursor compares exactly.
 */
@Service
public class NotificationFeedService {

  /** The largest page a caller can ask for. */
  public static final int MAX_LIMIT = 50;

  private static final Pattern ID = Pattern.compile("[0-9A-Za-z]{26}");

  /** Plain digits only: a sign would parse as a negative epoch and is not a cursor we write. */
  private static final Pattern MILLIS = Pattern.compile("[0-9]{1,15}");

  /**
   * The end of year 9999, the last instant a cursor may name. Stays inside Postgres timestamptz.
   */
  private static final long MAX_CURSOR_MILLIS =
      Instant.parse("9999-12-31T23:59:59.999Z").toEpochMilli();

  private final NotificationRepository notifications;

  public NotificationFeedService(NotificationRepository notifications) {
    this.notifications = notifications;
  }

  /** One page of a feed. {@code nextCursor} is {@code null} on the last page. */
  public record Page(List<Notification> items, String nextCursor) {}

  /**
   * Writes a feed row for the user unless one already exists for this source event. Safe to call
   * again for a redelivered event.
   *
   * @return {@code true} when a row was written, {@code false} for a duplicate
   */
  @Transactional
  public boolean insertIfAbsent(
      String userId,
      String orgId,
      NotificationEvent event,
      String sourceEventId,
      String title,
      String body,
      String link) {
    int written =
        notifications.insertIfAbsent(
            Ids.newUlid(),
            userId,
            orgId,
            event.name(),
            sourceEventId,
            title,
            body,
            link,
            Instant.now().truncatedTo(ChronoUnit.MILLIS));
    return written == 1;
  }

  /**
   * Returns one page of the user's rows, newest first.
   *
   * @param cursor the {@code nextCursor} of the previous page, or {@code null} for the first page
   * @param limit the page size; values above {@link #MAX_LIMIT} are clamped to it
   * @throws AppException {@code VALIDATION_FAILED} for a limit below 1 or a malformed cursor
   */
  @Transactional(readOnly = true)
  public Page page(String userId, String cursor, int limit) {
    if (limit < 1) {
      throw new AppException(ErrorCode.VALIDATION_FAILED, "limit must be at least 1");
    }
    int size = Math.min(limit, MAX_LIMIT);
    // One extra row tells us whether a further page exists.
    PageRequest fetch = PageRequest.of(0, size + 1);
    List<Notification> rows =
        cursor == null
            ? notifications.findByUserIdOrderByCreatedAtDescIdDesc(userId, fetch)
            : afterCursor(userId, parseCursor(cursor), fetch);

    if (rows.size() <= size) {
      return new Page(rows, null);
    }
    List<Notification> items = rows.subList(0, size);
    return new Page(items, cursorOf(items.get(size - 1)));
  }

  /** The user's newest row across every organization, if they have any. */
  @Transactional(readOnly = true)
  public Optional<Notification> latest(String userId) {
    return notifications.findFirstByUserIdOrderByCreatedAtDescIdDesc(userId);
  }

  /** Number of the user's unread rows across every organization. */
  @Transactional(readOnly = true)
  public long unreadCount(String userId) {
    return notifications.countByUserIdAndReadAtIsNull(userId);
  }

  /**
   * Marks the given rows read. Ids that are not the user's are ignored.
   *
   * @return the user's unread count after the change
   */
  @Transactional
  public long markRead(String userId, Collection<String> ids) {
    if (!ids.isEmpty()) {
      notifications.markRead(userId, ids, Instant.now());
    }
    return unreadCount(userId);
  }

  /**
   * Marks every unread row of the user read.
   *
   * @return the user's unread count after the change, which is 0
   */
  @Transactional
  public long markAllRead(String userId) {
    notifications.markAllRead(userId, Instant.now());
    return unreadCount(userId);
  }

  /** Deletes every row created before the cutoff. Returns the number of rows deleted. */
  @Transactional
  public int purgeOlderThan(Instant cutoff) {
    return notifications.deleteCreatedBefore(cutoff);
  }

  private List<Notification> afterCursor(String userId, Cursor position, PageRequest fetch) {
    return notifications.findAfter(userId, position.createdAt(), position.id(), fetch);
  }

  private static String cursorOf(Notification row) {
    return row.getCreatedAt().toEpochMilli() + "_" + row.getId();
  }

  private static Cursor parseCursor(String cursor) {
    int separator = cursor.indexOf('_');
    if (separator < 1) {
      throw invalidCursor();
    }
    String millis = cursor.substring(0, separator);
    String id = cursor.substring(separator + 1);
    if (!MILLIS.matcher(millis).matches() || !ID.matcher(id).matches()) {
      throw invalidCursor();
    }
    long epochMillis = Long.parseLong(millis);
    if (epochMillis > MAX_CURSOR_MILLIS) {
      throw invalidCursor();
    }
    return new Cursor(Instant.ofEpochMilli(epochMillis), id);
  }

  private static AppException invalidCursor() {
    return new AppException(ErrorCode.VALIDATION_FAILED, "cursor is malformed");
  }

  private record Cursor(Instant createdAt, String id) {}
}
