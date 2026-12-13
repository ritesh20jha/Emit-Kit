package dev.emitkit.api.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.id.Ids;
import dev.emitkit.domain.Notification;
import dev.emitkit.domain.NotificationEvent;
import dev.emitkit.domain.NotificationRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * NTF-06: the feed store. Inserts are idempotent per (source event, user), pages are keyset-ordered
 * by {@code created_at DESC, id DESC}, and mark-read and unread counts only ever touch the caller's
 * rows. Rows with a chosen {@code created_at} are inserted directly so the tests control time.
 */
@SpringBootTest(
    properties = {
      "emitkit.vault.cipher=local",
      GitHubTestCredentials.CLIENT_ID,
      GitHubTestCredentials.CLIENT_SECRET
    })
@Import({RedisTestConfig.class, PostgresTestConfig.class})
class NTF06StoreIT {

  @Autowired private NotificationFeedService feed;
  @Autowired private NotificationRepository notifications;
  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository organizations;
  @Autowired private JdbcClient jdbc;
  @Autowired private PlatformTransactionManager transactions;

  private User userA;
  private User userB;
  private Organization orgA;
  private Organization orgB;

  @BeforeEach
  void setUp() {
    userA = users.save(newUser());
    userB = users.save(newUser());
    orgA = organizations.save(newOrg());
    orgB = organizations.save(newOrg());
  }

  @AfterEach
  void tearDown() {
    // notifications cascade on user and organization delete.
    users.deleteAll(List.of(userA, userB));
    organizations.deleteAll(List.of(orgA, orgB));
  }

  @Test
  void insertIfAbsent_sameEventAndUserTwice_secondReturnsFalse_oneRow() {
    String source = Ids.newUlid();

    boolean first = insert(userA, orgA, source);
    boolean second = insert(userA, orgA, source);

    assertThat(first).isTrue();
    assertThat(second).isFalse();
    assertThat(countFor(userA)).isOne();
  }

  @Test
  void insertIfAbsent_insideTransaction_duplicateDoesNotAbortTransaction() {
    String sourceA = Ids.newUlid();
    String sourceB = Ids.newUlid();

    new TransactionTemplate(transactions)
        .executeWithoutResult(status -> {
          assertThat(insert(userA, orgA, sourceA)).isTrue();
          assertThat(insert(userA, orgA, sourceA)).isFalse();
          assertThat(insert(userA, orgA, sourceB)).isTrue();
        });

    assertThat(countFor(userA)).isEqualTo(2);
  }

  @Test
  void list_45RowsSomeSharingCreatedAt_pagesOf20_noRepeatsNoGaps() {
    Instant base = Instant.now().minus(Duration.ofDays(1)).truncatedTo(ChronoUnit.MILLIS);
    List<String> inserted = new ArrayList<>();
    for (int i = 0; i < 35; i++) {
      inserted.add(insertRow(userA, orgA, base.plusSeconds(i)));
    }
    for (int i = 0; i < 10; i++) {
      inserted.add(insertRow(userA, orgA, base.plusSeconds(100)));
    }

    NotificationFeedService.Page first = feed.page(userA.getId(), null, 20);
    NotificationFeedService.Page second = feed.page(userA.getId(), first.nextCursor(), 20);
    NotificationFeedService.Page third = feed.page(userA.getId(), second.nextCursor(), 20);

    assertThat(first.items()).hasSize(20);
    assertThat(second.items()).hasSize(20);
    assertThat(third.items()).hasSize(5);
    assertThat(third.nextCursor()).isNull();

    List<String> seen = new ArrayList<>();
    first.items().forEach(n -> seen.add(n.getId()));
    second.items().forEach(n -> seen.add(n.getId()));
    third.items().forEach(n -> seen.add(n.getId()));
    // Inserted in ascending created_at and ULID order, so newest first is the reverse.
    Collections.reverse(inserted);
    assertThat(seen).containsExactlyElementsOf(inserted);
  }

  @Test
  void page_malformedCursor_throwsValidationFailed() {
    assertThatThrownBy(() -> feed.page(userA.getId(), "not-a-cursor", 20))
        .isInstanceOfSatisfying(
            AppException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION_FAILED));
  }

  @Test
  void page_limitBelowOne_throwsValidationFailed() {
    assertThatThrownBy(() -> feed.page(userA.getId(), null, 0))
        .isInstanceOfSatisfying(
            AppException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION_FAILED));
  }

  @Test
  void page_cursorOutOfRange_throwsValidationFailed() {
    String id = Ids.newUlid();
    // Long.MAX_VALUE millis, and the first millisecond past year 9999.
    for (String cursor : List.of("9223372036854775807_" + id, "253402300800000_" + id)) {
      assertThatThrownBy(() -> feed.page(userA.getId(), cursor, 20))
          .isInstanceOfSatisfying(
              AppException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION_FAILED));
    }
  }

  @Test
  void page_signedCursor_throwsValidationFailed() {
    assertThatThrownBy(() -> feed.page(userA.getId(), "-5_" + Ids.newUlid(), 20))
        .isInstanceOfSatisfying(
            AppException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION_FAILED));
  }

  @Test
  void page_neverReturnsAnotherUsersRows() {
    Instant now = Instant.now();
    String mine = insertRow(userA, orgA, now);
    String theirs = insertRow(userB, orgB, now);

    List<String> aIds =
        feed.page(userA.getId(), null, 20).items().stream().map(Notification::getId).toList();
    List<String> bIds =
        feed.page(userB.getId(), null, 20).items().stream().map(Notification::getId).toList();

    assertThat(aIds).containsExactly(mine);
    assertThat(bIds).containsExactly(theirs);
  }

  @Test
  void page_exactly40RowsAtLimit20_secondPageHasNullCursor() {
    Instant base = Instant.now().minus(Duration.ofDays(1)).truncatedTo(ChronoUnit.MILLIS);
    for (int i = 0; i < 40; i++) {
      insertRow(userA, orgA, base.plusSeconds(i));
    }

    NotificationFeedService.Page first = feed.page(userA.getId(), null, 20);
    NotificationFeedService.Page second = feed.page(userA.getId(), first.nextCursor(), 20);

    assertThat(first.items()).hasSize(20);
    assertThat(first.nextCursor()).isNotNull();
    assertThat(second.items()).hasSize(20);
    assertThat(second.nextCursor()).isNull();
  }

  @Test
  void markRead_ids_onlyCallersRows_othersUnchanged() {
    Instant now = Instant.now();
    String mineRead = insertRow(userA, orgA, now);
    String mineUnread = insertRow(userA, orgA, now);
    String theirs = insertRow(userB, orgB, now);

    long unread = feed.markRead(userA.getId(), List.of(mineRead, theirs));

    assertThat(unread).isOne();
    assertThat(readAt(mineRead)).isNotNull();
    assertThat(readAt(mineUnread)).isNull();
    assertThat(readAt(theirs)).isNull();
  }

  @Test
  void markRead_all_setsReadAtOnUnreadRows() {
    Instant now = Instant.now();
    Instant earlier = now.minus(Duration.ofDays(2)).truncatedTo(ChronoUnit.MILLIS);
    String alreadyRead = insertRow(userA, orgA, now);
    jdbc.sql("update notifications set read_at = :at where id = :id")
        .param("at", Timestamp.from(earlier))
        .param("id", alreadyRead)
        .update();
    String unreadOne = insertRow(userA, orgA, now);
    String unreadTwo = insertRow(userA, orgB, now);
    String theirs = insertRow(userB, orgB, now);

    long unread = feed.markAllRead(userA.getId());

    assertThat(unread).isZero();
    assertThat(readAt(unreadOne)).isNotNull();
    assertThat(readAt(unreadTwo)).isNotNull();
    assertThat(readAt(alreadyRead)).isEqualTo(earlier);
    assertThat(readAt(theirs)).isNull();
  }

  @Test
  void unreadCount_countsAcrossOrgs() {
    Instant now = Instant.now();
    insertRow(userA, orgA, now);
    String readRow = insertRow(userA, orgB, now);
    insertRow(userA, orgB, now);
    insertRow(userB, orgA, now);
    feed.markRead(userA.getId(), List.of(readRow));

    assertThat(feed.unreadCount(userA.getId())).isEqualTo(2);
  }

  @Test
  void latest_returnsNewestRowAcrossOrgs() {
    Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
    insertRow(userA, orgA, now.minus(Duration.ofHours(1)));
    String newest = insertRow(userA, orgB, now);

    assertThat(feed.latest(userA.getId())).map(Notification::getId).contains(newest);
  }

  @Test
  void purge_deletesRowsOlderThan30Days_keepsNewer() {
    String old = insertRow(userA, orgA, Instant.now().minus(Duration.ofDays(31)));
    String recent = insertRow(userA, orgA, Instant.now().minus(Duration.ofDays(29)));

    feed.purgeOlderThan(Instant.now().minus(Duration.ofDays(30)));

    assertThat(notifications.findById(old)).isEmpty();
    assertThat(notifications.findById(recent)).isPresent();
  }

  private boolean insert(User user, Organization org, String sourceEventId) {
    return feed.insertIfAbsent(
        user.getId(),
        org.getId(),
        NotificationEvent.RUN_FAILED,
        sourceEventId,
        "Run failed: acme/petstore",
        "v1.4.0",
        "/runs/" + Ids.newUlid());
  }

  /** Inserts a row with an explicit created_at and returns its id. */
  private String insertRow(User user, Organization org, Instant createdAt) {
    String id = Ids.newUlid();
    jdbc.sql(
            "insert into notifications"
                + " (id, user_id, org_id, event, source_event_id, title, body, link, created_at)"
                + " values (:id, :userId, :orgId, 'RUN_FAILED', :source, 'Run failed',"
                + " 'v1.4.0', '/runs/x', :createdAt)")
        .param("id", id)
        .param("userId", user.getId())
        .param("orgId", org.getId())
        .param("source", Ids.newUlid())
        .param("createdAt", Timestamp.from(createdAt.truncatedTo(ChronoUnit.MILLIS)))
        .update();
    return id;
  }

  private Instant readAt(String id) {
    return notifications.findById(id).orElseThrow().getReadAt();
  }

  private long countFor(User user) {
    return jdbc.sql("select count(*) from notifications where user_id = :userId")
        .param("userId", user.getId())
        .query(Long.class)
        .single();
  }

  private static User newUser() {
    long githubId = ThreadLocalRandom.current().nextLong(1L, 1L << 40);
    return new User(
        null, githubId, "login-" + githubId, "Name", null, "https://avatars.example.com/u/1");
  }

  private static Organization newOrg() {
    String suffix = Ids.newUlid().toLowerCase();
    return new Organization(null, null, "vcs-" + suffix, "org-" + suffix, "Org", false, null);
  }
}
