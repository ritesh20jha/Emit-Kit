package dev.emitkit.api.notifications;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.api.flags.FlagTestSupport;
import dev.emitkit.api.flags.FlagTestSupport.FlagSwitch;
import dev.emitkit.common.flags.FeatureFlag;
import dev.emitkit.common.id.Ids;
import dev.emitkit.domain.NotificationEvent;
import dev.emitkit.domain.OrgMember;
import dev.emitkit.domain.OrgMemberRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.Role;
import dev.emitkit.domain.RoleSource;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import io.lettuce.core.api.async.RedisAsyncCommands;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * NTF-06: the feed REST endpoints under {@code /api/v1/me/notifications}. Each request is made by a
 * signed-in user, and the feed is only visible while {@code IN_APP_FEED} is on for one of the
 * user's organizations. The retention job is covered at the end.
 */
@SpringBootTest(
    properties = {
      "emitkit.vault.cipher=local",
      GitHubTestCredentials.CLIENT_ID,
      GitHubTestCredentials.CLIENT_SECRET
    })
@AutoConfigureMockMvc
@Import({RedisTestConfig.class, PostgresTestConfig.class, FlagTestSupport.class})
class NTF06FeedControllerIT {

  /** Boot 4 does not wire Spring Security's MockMvc support, so the security chain needs this. */
  @TestConfiguration(proxyBeanMethods = false)
  static class SecurityMockMvcSupport {
    @Bean
    MockMvcBuilderCustomizer securityMockMvc() {
      return builder -> builder.apply(springSecurity());
    }
  }

  private static final String LIST = "/api/v1/me/notifications";
  private static final String READ = "/api/v1/me/notifications/read";
  private static final Instant BASE = Instant.parse("2026-11-29T10:00:00Z");

  @Autowired private MockMvc mvc;
  @Autowired private FlagSwitch flags;
  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository organizations;
  @Autowired private OrgMemberRepository members;
  @Autowired private NotificationRetentionJob retention;
  @Autowired private JdbcClient jdbc;
  @Autowired private StringRedisTemplate redis;
  @Autowired private RedisConnectionFactory redisFactory;

  /** The signed-in user, a member of {@link #orgA} and {@link #orgB}. */
  private User caller;

  /** A second member of {@link #orgA}, whose rows the caller must never see. */
  private User other;

  private Organization orgA;
  private Organization orgB;

  @BeforeEach
  void setUp() {
    flags.resetAll();
    caller = users.save(newUser());
    other = users.save(newUser());
    orgA = organizations.save(newOrg());
    orgB = organizations.save(newOrg());
    members.save(new OrgMember(orgA.getId(), caller.getId(), Role.VIEWER, RoleSource.MANUAL));
    members.save(new OrgMember(orgB.getId(), caller.getId(), Role.VIEWER, RoleSource.MANUAL));
    members.save(new OrgMember(orgA.getId(), other.getId(), Role.VIEWER, RoleSource.MANUAL));
    flags.allowOrgs(FeatureFlag.IN_APP_FEED, orgA.getId());
  }

  @AfterEach
  void tearDown() {
    flags.resetAll();
    // org_members has no cascade, so it goes first. Notifications cascade from users and orgs.
    jdbc.sql("delete from org_members where org_id = :a or org_id = :b")
        .param("a", orgA.getId())
        .param("b", orgB.getId())
        .update();
    users.deleteAll(List.of(caller, other));
    organizations.deleteAll(List.of(orgA, orgB));
  }

  @Test
  void list_returnsItemsNewestFirstWithUnreadCount() throws Exception {
    String oldest = seed(caller, orgA, BASE, "Oldest");
    String middle = seed(caller, orgA, BASE.plusSeconds(1), "Middle");
    String newest = seed(caller, orgA, BASE.plusSeconds(2), "Newest");
    markReadDirectly(oldest);

    mvc.perform(get(LIST).with(signedInAs(caller)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items", hasSize(3)))
        .andExpect(jsonPath("$.items[0].id").value(newest))
        .andExpect(jsonPath("$.items[0].event").value("RUN_FAILED"))
        .andExpect(jsonPath("$.items[0].title").value("Newest"))
        .andExpect(jsonPath("$.items[0].body").value("v1.4.0"))
        .andExpect(jsonPath("$.items[0].link").value("/runs/run-1"))
        .andExpect(jsonPath("$.items[0].readAt").value(nullValue()))
        .andExpect(jsonPath("$.items[0].createdAt").value("2026-11-29T10:00:02Z"))
        .andExpect(jsonPath("$.items[1].id").value(middle))
        .andExpect(jsonPath("$.items[2].id").value(oldest))
        .andExpect(jsonPath("$.items[2].readAt").isNotEmpty())
        .andExpect(jsonPath("$.nextCursor").value(nullValue()))
        .andExpect(jsonPath("$.unreadCount").value(2));
  }

  @Test
  void list_cursorPagesWithoutRepeats() throws Exception {
    // Two rows share a created_at, so the id tie-break is part of the walk.
    List<String> expected = new ArrayList<>();
    expected.add(seed(caller, orgA, BASE.plusSeconds(5), "a"));
    expected.add(seed(caller, orgA, BASE.plusSeconds(4), "b"));
    expected.add(seed(caller, orgA, BASE.plusSeconds(4), "c"));
    expected.add(seed(caller, orgA, BASE.plusSeconds(3), "d"));
    expected.add(seed(caller, orgA, BASE.plusSeconds(2), "e"));
    expected.add(seed(caller, orgA, BASE.plusSeconds(1), "f"));
    List<String> seen = new ArrayList<>();
    String cursor = null;
    int pages = 0;
    do {
      var request = get(LIST).param("limit", "2").with(signedInAs(caller));
      if (cursor != null) {
        request = request.param("cursor", cursor);
      }
      String body =
          mvc.perform(request)
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();
      List<String> ids = JsonPath.read(body, "$.items[*].id");
      seen.addAll(ids);
      cursor = JsonPath.read(body, "$.nextCursor");
      pages++;
    } while (cursor != null && pages < 10);

    assertThat(pages).isEqualTo(3);
    assertThat(seen).hasSize(6).doesNotHaveDuplicates();
    // The oracle is the database's own order: created_at DESC, id DESC.
    assertThat(seen).containsExactlyElementsOf(feedOrder(caller));
    assertThat(expected).containsExactlyInAnyOrderElementsOf(seen);
  }

  @Test
  void list_malformedCursor_returns400() throws Exception {
    mvc.perform(get(LIST).param("cursor", "abc").with(signedInAs(caller)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void list_limit80_clampedTo50() throws Exception {
    for (int i = 0; i < 55; i++) {
      seed(caller, orgA, BASE.plusSeconds(i), "row " + i);
    }

    mvc.perform(get(LIST).param("limit", "80").with(signedInAs(caller)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items", hasSize(50)))
        .andExpect(jsonPath("$.nextCursor").isNotEmpty())
        .andExpect(jsonPath("$.unreadCount").value(55));
  }

  @Test
  void list_limitBelowOne_returns400() throws Exception {
    mvc.perform(get(LIST).param("limit", "0").with(signedInAs(caller)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void markRead_byIds_setsReadAt_returnsUnreadCount() throws Exception {
    String first = seed(caller, orgA, BASE, "one");
    String second = seed(caller, orgA, BASE.plusSeconds(1), "two");
    String third = seed(caller, orgA, BASE.plusSeconds(2), "three");

    mvc.perform(
            markRead("{\"ids\":[\"" + first + "\",\"" + second + "\"]}").with(signedInAs(caller)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.unreadCount").value(1));

    assertThat(isRead(first)).isTrue();
    assertThat(isRead(second)).isTrue();
    assertThat(isRead(third)).isFalse();
  }

  @Test
  void markRead_all_returnsZeroUnread() throws Exception {
    seed(caller, orgA, BASE, "one");
    seed(caller, orgB, BASE.plusSeconds(1), "two");

    mvc.perform(markRead("{\"all\":true}").with(signedInAs(caller)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.unreadCount").value(0));
  }

  @Test
  void markRead_neitherIdsNorAll_returns400() throws Exception {
    mvc.perform(markRead("{}").with(signedInAs(caller)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void markRead_bothIdsAndAll_returns400() throws Exception {
    String id = seed(caller, orgA, BASE, "one");

    mvc.perform(markRead("{\"ids\":[\"" + id + "\"],\"all\":true}").with(signedInAs(caller)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    assertThat(isRead(id)).isFalse();
  }

  @Test
  void markRead_moreThan100Ids_returns400() throws Exception {
    List<String> ids = new ArrayList<>();
    for (int i = 0; i < 101; i++) {
      ids.add("\"" + Ids.newUlid() + "\"");
    }

    mvc.perform(markRead("{\"ids\":[" + String.join(",", ids) + "]}").with(signedInAs(caller)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void markRead_publishesChangedToCallerChannel() throws Exception {
    String id = seed(caller, orgA, BASE, "one");
    List<String> received = new CopyOnWriteArrayList<>();
    String channel = "feed:user:" + caller.getId();
    RedisMessageListenerContainer container = new RedisMessageListenerContainer();
    container.setConnectionFactory(redisFactory);
    container.afterPropertiesSet();
    container.start();
    try {
      container.addMessageListener(
          (message, pattern) ->
              received.add(
                  new String(message.getChannel(), UTF_8)
                      + "|"
                      + new String(message.getBody(), UTF_8)),
          List.of(new ChannelTopic(channel)));
      await(() -> subscriberCount(channel) >= 1);

      mvc.perform(markRead("{\"ids\":[\"" + id + "\"]}").with(signedInAs(caller)))
          .andExpect(status().isOk());

      await(() -> received.size() == 1);
      assertThat(received).containsExactly(channel + "|changed");
    } finally {
      container.stop();
      container.destroy();
    }
  }

  @Test
  void otherUsersRows_notListed_andNotMarkedRead() throws Exception {
    String mine = seed(caller, orgA, BASE, "mine");
    String theirs = seed(other, orgA, BASE.plusSeconds(1), "theirs");
    String theirsToo = seed(other, orgA, BASE.plusSeconds(2), "theirs too");

    mvc.perform(get(LIST).with(signedInAs(caller)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items", hasSize(1)))
        .andExpect(jsonPath("$.items[0].id").value(mine))
        .andExpect(jsonPath("$.unreadCount").value(1));

    mvc.perform(
            markRead("{\"ids\":[\"" + theirs + "\",\"" + theirsToo + "\"]}")
                .with(signedInAs(caller)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.unreadCount").value(1));

    assertThat(isRead(theirs)).isFalse();
    assertThat(isRead(theirsToo)).isFalse();
    assertThat(isRead(mine)).isFalse();
  }

  @Test
  void flagOffForAllCallerOrgs_returns404() throws Exception {
    flags.resetAll();
    seed(caller, orgA, BASE, "one");

    mvc.perform(get(LIST).with(signedInAs(caller)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    mvc.perform(markRead("{\"all\":true}").with(signedInAs(caller)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
  }

  @Test
  void flagOnForOneOfTwoCallerOrgs_returns200() throws Exception {
    // The default setUp allowlists orgA only. Allowlist orgB instead, so the caller's second org
    // is the one that turns the feed on.
    flags.allowOrgs(FeatureFlag.IN_APP_FEED, orgB.getId());

    mvc.perform(get(LIST).with(signedInAs(caller))).andExpect(status().isOk());
    mvc.perform(markRead("{\"all\":true}").with(signedInAs(caller))).andExpect(status().isOk());
  }

  @Test
  void retentionJob_deletesRowsOlderThan30Days() {
    Instant now = Instant.now();
    String old = seed(caller, orgA, now.minus(31, ChronoUnit.DAYS), "old");
    String recent = seed(caller, orgA, now.minus(29, ChronoUnit.DAYS), "recent");

    retention.run();

    assertThat(exists(old)).isFalse();
    assertThat(exists(recent)).isTrue();
  }

  // ---- helpers ----

  private static RequestPostProcessor signedInAs(User user) {
    return authentication(
        new OAuth2AuthenticationToken(
            new EmitKitUser(user.getId(), user.getLogin()), List.of(), "github"));
  }

  private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder markRead(
      String json) {
    return post(READ).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json);
  }

  /** Inserts an unread row for the user with an explicit created_at, and returns its id. */
  private String seed(User user, Organization org, Instant createdAt, String title) {
    String id = Ids.newUlid();
    jdbc.sql(
            "insert into notifications"
                + " (id, user_id, org_id, event, source_event_id, title, body, link, created_at)"
                + " values (:id, :userId, :orgId, :event, :source, :title, 'v1.4.0',"
                + " '/runs/run-1', :createdAt)")
        .param("id", id)
        .param("userId", user.getId())
        .param("orgId", org.getId())
        .param("event", NotificationEvent.RUN_FAILED.name())
        .param("source", Ids.newUlid())
        .param("title", title)
        .param("createdAt", Timestamp.from(createdAt.truncatedTo(ChronoUnit.MILLIS)))
        .update();
    return id;
  }

  private void markReadDirectly(String id) {
    jdbc.sql("update notifications set read_at = :now where id = :id")
        .param("now", Timestamp.from(Instant.now()))
        .param("id", id)
        .update();
  }

  private boolean isRead(String id) {
    return jdbc.sql("select read_at is not null from notifications where id = :id")
        .param("id", id)
        .query(Boolean.class)
        .single();
  }

  private boolean exists(String id) {
    return jdbc.sql("select count(*) from notifications where id = :id")
            .param("id", id)
            .query(Long.class)
            .single()
        == 1L;
  }

  /** The user's row ids in the database's feed order: created_at DESC, id DESC. */
  private List<String> feedOrder(User user) {
    return jdbc.sql(
            "select id from notifications where user_id = :userId"
                + " order by created_at desc, id desc")
        .param("userId", user.getId())
        .query(String.class)
        .list();
  }

  /** PUBSUB NUMSUB for one channel. Spring's execute() cannot read a multi-bulk reply. */
  private long subscriberCount(String channel) {
    return redis.execute(
        (RedisCallback<Long>)
            connection -> {
              @SuppressWarnings("unchecked")
              RedisAsyncCommands<byte[], byte[]> lettuce =
                  (RedisAsyncCommands<byte[], byte[]>) connection.getNativeConnection();
              return lettuce
                  .pubsubNumsub(channel.getBytes(UTF_8))
                  .toCompletableFuture()
                  .join()
                  .values()
                  .stream()
                  .findFirst()
                  .orElse(0L);
            });
  }

  private static void await(BooleanSupplier condition) {
    long deadline = System.nanoTime() + SECONDS.toNanos(10);
    while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
      try {
        Thread.sleep(50);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      }
    }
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
