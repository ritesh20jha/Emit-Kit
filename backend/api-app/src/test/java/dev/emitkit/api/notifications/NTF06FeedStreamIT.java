package dev.emitkit.api.notifications;

import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.boot.test.context.SpringBootTest.WebEnvironment.RANDOM_PORT;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RedisTestConfig;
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
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * NTF-06: the live feed stream at {@code /api/v1/me/notifications/stream}, read over real HTTP. The
 * caller signs in through the GitHub login flow against a WireMock GitHub, as {@code OAuthLoginIT}
 * does, so the request carries a real session cookie.
 */
@SpringBootTest(
    webEnvironment = RANDOM_PORT,
    properties = {
      "emitkit.vault.cipher=local",
      "emitkit.feed.heartbeat=200ms",
      GitHubTestCredentials.CLIENT_ID,
      GitHubTestCredentials.CLIENT_SECRET
    })
@Import({RedisTestConfig.class, PostgresTestConfig.class, FlagTestSupport.class})
class NTF06FeedStreamIT {

  private static final String SCOPES = "repo,read:org,workflow,user:email,write:repo_hook";
  private static final long CALLER_GITHUB_ID = 4201;
  private static final String CALLER_LOGIN = "feedcaller";
  private static final Duration WAIT = Duration.ofSeconds(10);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final WireMockServer GITHUB =
      new WireMockServer(WireMockConfiguration.options().dynamicPort());

  static {
    GITHUB.start();
  }

  @AfterAll
  static void stopGitHub() {
    GITHUB.stop();
  }

  @DynamicPropertySource
  static void gitHubEndpoints(DynamicPropertyRegistry registry) {
    // The org sync that each login starts is left unstubbed, so it fails before writing anything.
    registry.add("emitkit.github.api-url", GITHUB::baseUrl);
    registry.add(
        "spring.security.oauth2.client.provider.github.authorization-uri",
        () -> GITHUB.baseUrl() + "/login/oauth/authorize");
    registry.add(
        "spring.security.oauth2.client.provider.github.token-uri",
        () -> GITHUB.baseUrl() + "/login/oauth/access_token");
    registry.add(
        "spring.security.oauth2.client.provider.github.user-info-uri",
        () -> GITHUB.baseUrl() + "/user");
  }

  @LocalServerPort private int port;
  @Autowired private FlagSwitch flags;
  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository organizations;
  @Autowired private OrgMemberRepository members;
  @Autowired private JdbcClient jdbc;
  @Autowired private StringRedisTemplate redis;

  private final HttpClient http =
      HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

  private final List<Sse> open = new ArrayList<>();

  private String session;
  private User caller;
  private User other;
  private Organization orgA;

  @BeforeEach
  void setUp() throws Exception {
    flags.resetAll();
    orgA = organizations.save(newOrg());
    session = loginAs(CALLER_GITHUB_ID, CALLER_LOGIN, "gho_feed_" + CALLER_GITHUB_ID);
    caller = users.findByGithubId(CALLER_GITHUB_ID).orElseThrow();
    other = users.save(newUser());
    members.save(new OrgMember(orgA.getId(), caller.getId(), Role.VIEWER, RoleSource.MANUAL));
    members.save(new OrgMember(orgA.getId(), other.getId(), Role.VIEWER, RoleSource.MANUAL));
    flags.allowOrgs(FeatureFlag.IN_APP_FEED, orgA.getId());
  }

  @AfterEach
  void tearDown() {
    open.forEach(Sse::close);
    open.clear();
    flags.resetAll();
    // org_members and oauth_accounts have no cascade from users, so they go first.
    jdbc.sql("delete from org_members where org_id = :org").param("org", orgA.getId()).update();
    jdbc.sql("delete from oauth_accounts where user_id = :user")
        .param("user", caller.getId())
        .update();
    users.deleteAll(List.of(caller, other));
    organizations.delete(orgA);
  }

  @Test
  void connect_sendsCurrentStateAsFeedFrame() throws Exception {
    seed(caller, orgA, Instant.now().minusSeconds(60), "older");
    String newest = seed(caller, orgA, Instant.now().minusSeconds(30), "newer");

    Sse sse = connect();
    Frame frame = sse.frame();

    assertThat(frame.event()).isEqualTo("feed");
    assertThat(frame.id()).isEqualTo(frame.data().get("seq").asString());
    assertThat(frame.data().get("unreadCount").asLong()).isEqualTo(2);
    assertThat(frame.data().get("latest").get("id").asString()).isEqualTo(newest);
  }

  @Test
  void changedMessage_sendsNewStateFrame() throws Exception {
    seed(caller, orgA, Instant.now().minusSeconds(60), "older");
    seed(caller, orgA, Instant.now().minusSeconds(30), "newer");
    Sse sse = connect();
    assertThat(sse.frame().data().get("unreadCount").asLong()).isEqualTo(2);
    awaitSubscribed(caller);

    String added = seed(caller, orgA, Instant.now(), "added");
    publishChanged(caller);
    Frame frame = sse.frame();

    assertThat(frame.data().get("unreadCount").asLong()).isEqualTo(3);
    assertThat(frame.data().get("latest").get("id").asString()).isEqualTo(added);
  }

  @Test
  void seq_strictlyIncreasesAcrossFrames() throws Exception {
    Sse sse = connect();
    List<Long> seqs = new ArrayList<>();
    seqs.add(sse.frame().data().get("seq").asLong());
    awaitSubscribed(caller);

    for (int i = 0; i < 2; i++) {
      publishChanged(caller);
      seqs.add(sse.frame().data().get("seq").asLong());
    }

    assertThat(seqs).hasSize(3);
    for (int i = 1; i < seqs.size(); i++) {
      assertThat(seqs.get(i)).isGreaterThan(seqs.get(i - 1));
    }
  }

  @Test
  void noRows_latestIsNull_unreadZero() throws Exception {
    Sse sse = connect();
    Frame frame = sse.frame();

    assertThat(frame.data().get("unreadCount").asLong()).isZero();
    assertThat(frame.data().get("latest").isNull()).isTrue();
  }

  @Test
  void otherUsersChannel_sendsNoFrame() throws Exception {
    Sse sse = connect();
    sse.frame();
    awaitSubscribed(caller);

    redis.convertAndSend("feed:user:" + other.getId(), "changed");

    // A negative check can only wait a bounded window. Heartbeats arrive inside it and are skipped.
    assertThat(sse.feedFramesWithin(Duration.ofSeconds(1))).isZero();
  }

  @Test
  void heartbeat_sentWhenIdle() throws Exception {
    Sse sse = connect();
    sse.frame();

    assertThat(sse.awaitHeartbeat()).isTrue();
  }

  @Test
  void flagOff_returns404() throws Exception {
    flags.resetAll();

    HttpResponse<String> response =
        http.send(
            request("/api/v1/me/notifications/stream")
                .header("Cookie", "SESSION=" + session)
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());

    assertThat(response.statusCode()).isEqualTo(404);
    assertThat(JSON.readTree(response.body()).get("code").asString()).isEqualTo("NOT_FOUND");
  }

  // ---- helpers ----

  /** Opens the caller's stream and returns once the response headers have arrived. */
  private Sse connect() throws Exception {
    HttpResponse<InputStream> response =
        http.send(
            request("/api/v1/me/notifications/stream")
                .header("Accept", "text/event-stream")
                .header("Cookie", "SESSION=" + session)
                .timeout(WAIT)
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofInputStream());
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("Content-Type").orElse(""))
        .startsWith("text/event-stream");
    Sse sse = new Sse(response.body());
    open.add(sse);
    return sse;
  }

  private HttpRequest.Builder request(String path) {
    return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
  }

  /** Publishes the way the consumer and the mark-read endpoint do. */
  private void publishChanged(User user) {
    redis.convertAndSend("feed:user:" + user.getId(), "changed");
  }

  /** Waits until Redis reports a subscriber on the caller's channel, so a publish is not lost. */
  private void awaitSubscribed(User user) {
    String channel = "feed:user:" + user.getId();
    await(() -> subscriberCount(channel) >= 1);
    assertThat(subscriberCount(channel)).isGreaterThanOrEqualTo(1);
  }

  /** Signs in through the GitHub login flow and returns the session cookie. */
  private String loginAs(long githubId, String login, String token) throws Exception {
    String code = "code-" + token;
    stubGitHub(githubId, login, token, code);

    HttpResponse<String> start =
        http.send(
            request("/oauth2/authorization/github").GET().build(),
            HttpResponse.BodyHandlers.ofString());
    assertThat(start.statusCode()).isEqualTo(302);
    String state =
        UriComponentsBuilder.fromUriString(start.headers().firstValue("Location").orElseThrow())
            .build()
            .getQueryParams()
            .getFirst("state");

    HttpResponse<String> callback =
        http.send(
            request("/login/oauth2/code/github?code=" + code + "&state=" + state)
                .header("Cookie", "SESSION=" + cookieValue(start, "SESSION"))
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertThat(callback.statusCode()).isEqualTo(302);
    return cookieValue(callback, "SESSION");
  }

  private static void stubGitHub(long githubId, String login, String token, String code) {
    GITHUB.stubFor(
        post(urlPathEqualTo("/login/oauth/access_token"))
            .withRequestBody(containing("code=" + code))
            .willReturn(
                okJson(
                    "{\"access_token\":\""
                        + token
                        + "\",\"token_type\":\"bearer\",\"scope\":\""
                        + SCOPES
                        + "\"}")));
    GITHUB.stubFor(
        get(urlPathEqualTo("/user"))
            .withHeader("Authorization", equalTo("Bearer " + token))
            .willReturn(
                okJson(
                    "{\"id\":"
                        + githubId
                        + ",\"login\":\""
                        + login
                        + "\",\"name\":\"Feed Caller\",\"email\":null,"
                        + "\"avatar_url\":\"https://avatars.example.com/u/"
                        + githubId
                        + "\"}")));
  }

  private static String cookieValue(HttpResponse<?> response, String name) {
    String prefix = name + "=";
    String header =
        response.headers().allValues("Set-Cookie").stream()
            .filter(cookie -> cookie.startsWith(prefix))
            .findFirst()
            .orElseThrow(() -> new AssertionError("no Set-Cookie for " + name));
    return header.substring(prefix.length()).split(";", 2)[0];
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

  /** One parsed {@code feed} frame. */
  record Frame(String event, String id, JsonNode data) {}

  /**
   * An open event stream. A reader thread queues the lines, so every wait is a bounded poll.
   * Closing it ends the connection, and the server drops the subscription on its next write.
   */
  private static final class Sse {

    private static final String END = "<end of stream>";

    private final InputStream body;
    private final BlockingQueue<String> lines = new LinkedBlockingQueue<>();

    Sse(InputStream body) {
      this.body = body;
      Thread reader =
          Thread.ofPlatform()
              .daemon()
              .name("feed-stream-test")
              .start(() -> {
                try (BufferedReader in = new BufferedReader(new InputStreamReader(body, UTF_8))) {
                  String line;
                  while ((line = in.readLine()) != null) {
                    lines.add(line);
                  }
                } catch (IOException closed) {
                  // The test closed the stream, or the server did.
                } finally {
                  lines.add(END);
                }
              });
      assertThat(reader.isAlive()).isTrue();
    }

    /** The next feed frame, skipping heartbeats. Fails if none arrives in time. */
    Frame frame() throws InterruptedException {
      while (true) {
        List<String> block = block(WAIT);
        assertThat(block).as("a block of the stream within the wait").isNotNull();
        if (isFeed(block)) {
          return parse(block);
        }
      }
    }

    /** Counts feed frames that arrive within the window. */
    int feedFramesWithin(Duration window) throws InterruptedException {
      long deadline = System.nanoTime() + window.toNanos();
      int count = 0;
      while (true) {
        long left = deadline - System.nanoTime();
        if (left <= 0) {
          return count;
        }
        List<String> block = block(Duration.ofNanos(left));
        if (block == null) {
          return count;
        }
        if (isFeed(block)) {
          count++;
        }
      }
    }

    /** Waits for a heartbeat comment. True when one arrives in time. */
    boolean awaitHeartbeat() throws InterruptedException {
      long deadline = System.nanoTime() + WAIT.toNanos();
      while (true) {
        long left = deadline - System.nanoTime();
        if (left <= 0) {
          return false;
        }
        List<String> block = block(Duration.ofNanos(left));
        if (block == null) {
          return false;
        }
        if (block.size() == 1
            && block.get(0).startsWith(":")
            && block.get(0).contains("heartbeat")) {
          return true;
        }
      }
    }

    /** The lines of the next block, up to a blank line. Null when the wait runs out first. */
    private List<String> block(Duration timeout) throws InterruptedException {
      List<String> block = new ArrayList<>();
      long deadline = System.nanoTime() + timeout.toNanos();
      while (true) {
        long left = deadline - System.nanoTime();
        String line =
            left <= 0 ? null : lines.poll(left, java.util.concurrent.TimeUnit.NANOSECONDS);
        if (line == null) {
          return null;
        }
        if (END.equals(line)) {
          throw new AssertionError("the stream ended before the expected event");
        }
        if (line.isEmpty()) {
          if (!block.isEmpty()) {
            return block;
          }
        } else {
          block.add(line);
        }
      }
    }

    private static boolean isFeed(List<String> block) {
      return block.stream()
          .anyMatch(line -> line.startsWith("event:") && "feed".equals(line.substring(6).trim()));
    }

    private static Frame parse(List<String> block) {
      String event = null;
      String id = null;
      JsonNode data = null;
      for (String line : block) {
        if (line.startsWith("event:")) {
          event = line.substring("event:".length()).trim();
        } else if (line.startsWith("id:")) {
          id = line.substring("id:".length()).trim();
        } else if (line.startsWith("data:")) {
          data = JSON.readTree(line.substring("data:".length()).trim());
        }
      }
      assertThat(data).as("data line of the frame").isNotNull();
      return new Frame(event, id, data);
    }

    void close() {
      try {
        body.close();
      } catch (IOException ignored) {
        // Already closed.
      }
    }
  }
}
