package dev.emitkit.vcs.github;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.findAll;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.common.Json;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import dev.emitkit.vcs.CommitState;
import dev.emitkit.vcs.IssueComment;
import dev.emitkit.vcs.PullRequestFile;
import dev.emitkit.vcs.VcsClient;
import dev.emitkit.vcs.error.VcsNotFoundException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

@WireMockTest
class GitHubVcsClientCommentsTest {

  private static final String REPO = "/repos/acme/api";
  private static final String COMMENTS_OF_7 = REPO + "/issues/7/comments";
  private static final String EDIT_COMMENT_11 = REPO + "/issues/comments/11";

  private VcsClient client;
  private String base;

  @BeforeEach
  void setUp(WireMockRuntimeInfo wm) {
    base = wm.getHttpBaseUrl();
    // The client looks up the identity and the repository first.
    stubFor(get(urlPathEqualTo("/user")).willReturn(okJson(body("user.json"))));
    stubFor(
        get(urlPathEqualTo(REPO))
            .willReturn(
                okJson(
                    "{\"name\":\"api\",\"full_name\":\"acme/api\",\"owner\":{\"login\":\"acme\"}}")));
    client = provider(wm, null).forUser("token");
  }

  @Test
  void listComments_returnsIdBodyAuthorOldestFirst() {
    stubIssue(7);
    stubComments(7, comment(11, "first", "emitkit-bot"), comment(12, "second", "ritesh"));

    assertThat(client.listComments("acme/api", 7))
        .containsExactly(
            new IssueComment(11, "first", "emitkit-bot"), new IssueComment(12, "second", "ritesh"));
    verify(
        getRequestedFor(urlPathEqualTo(COMMENTS_OF_7)).withQueryParam("per_page", equalTo("100")));
  }

  @Test
  void listComments_deletedAuthor_hasNullAuthor() {
    stubIssue(7);
    // GitHub sends "user": null for a comment whose account was deleted.
    stubComments(
        7,
        "{\"id\":11,\"body\":\"gone\",\"url\":\"%s%s/issues/comments/11\",\"user\":null}"
            .formatted(base, REPO));

    assertThat(client.listComments("acme/api", 7))
        .containsExactly(new IssueComment(11, "gone", null));
  }

  @Test
  void updateComment_changesBody() {
    stubIssue(7);
    // The first listing, made by updateComment itself, shows the old body. The PATCH moves the
    // scenario on, so the listing after it shows the new body.
    stubFor(
        get(urlPathEqualTo(COMMENTS_OF_7))
            .inScenario("edit")
            .whenScenarioStateIs(Scenario.STARTED)
            .willReturn(
                okJson(list(comment(11, "old", "emitkit-bot"), comment(12, "other", "ritesh")))));
    stubFor(
        get(urlPathEqualTo(COMMENTS_OF_7))
            .inScenario("edit")
            .whenScenarioStateIs("edited")
            .willReturn(
                okJson(list(comment(11, "new", "emitkit-bot"), comment(12, "other", "ritesh")))));
    stubFor(
        patch(urlPathEqualTo(EDIT_COMMENT_11))
            .inScenario("edit")
            .whenScenarioStateIs(Scenario.STARTED)
            .willSetStateTo("edited")
            .willReturn(okJson(comment(11, "new", "emitkit-bot"))));

    client.updateComment("acme/api", 7, 11L, "new");

    verify(
        patchRequestedFor(urlPathEqualTo(EDIT_COMMENT_11))
            .withRequestBody(equalToJson("{\"body\":\"new\"}")));
    assertThat(client.listComments("acme/api", 7))
        .containsExactly(
            new IssueComment(11, "new", "emitkit-bot"), new IssueComment(12, "other", "ritesh"));
  }

  @Test
  void updateComment_missing_throwsNotFound() {
    stubIssue(7);
    stubComments(7, comment(11, "first", "emitkit-bot"), comment(12, "second", "ritesh"));
    stubFor(patch(urlPathMatching(".*/issues/comments/.*")).willReturn(okJson("{}")));

    assertThatThrownBy(() -> client.updateComment("acme/api", 7, 999L, "x"))
        .isInstanceOf(VcsNotFoundException.class);
    verify(0, patchRequestedFor(urlPathMatching(".*/issues/comments/.*")));
  }

  @Test
  void updateComment_commentOfOtherPr_throwsNotFound() {
    stubIssue(7);
    stubComments(7, comment(11, "old", "emitkit-bot"), comment(12, "other", "ritesh"));
    stubIssue(8);
    stubComments(8);
    stubFor(
        patch(urlPathEqualTo(EDIT_COMMENT_11)).willReturn(okJson(comment(11, "x", "emitkit-bot"))));

    assertThatThrownBy(() -> client.updateComment("acme/api", 8, 11L, "x"))
        .isInstanceOf(VcsNotFoundException.class);
    verify(0, patchRequestedFor(urlPathEqualTo(EDIT_COMMENT_11)));
    assertThat(client.listComments("acme/api", 7))
        .containsExactly(
            new IssueComment(11, "old", "emitkit-bot"), new IssueComment(12, "other", "ritesh"));
  }

  @Test
  void setCommitStatus_postsContextStateAndDescription() {
    stubStatuses();

    client.setCommitStatus("acme/api", "abc123", "emitkit/preview", CommitState.SUCCESS, "d", "u");

    verify(
        postRequestedFor(urlPathEqualTo(REPO + "/statuses/abc123"))
            .withRequestBody(
                equalToJson(
                    "{\"state\":\"success\",\"context\":\"emitkit/preview\","
                        + "\"description\":\"d\",\"target_url\":\"u\"}")));
  }

  @Test
  void setCommitStatus_nullTargetUrl_sendsNoTargetUrl() {
    stubStatuses();

    client.setCommitStatus("acme/api", "abc123", "emitkit/preview", CommitState.PENDING, "d", null);

    List<LoggedRequest> posts =
        findAll(postRequestedFor(urlPathEqualTo(REPO + "/statuses/abc123")));
    assertThat(posts).hasSize(1);
    Map<String, Object> sent = Json.read(posts.getFirst().getBodyAsString(), Map.class);
    assertThat(sent)
        .containsEntry("state", "pending")
        .containsEntry("context", "emitkit/preview")
        .containsEntry("description", "d");
    assertThat(sent.get("target_url")).isNull();
  }

  @Test
  void setCommitStatus_allStates_mapOneToOne() {
    stubStatuses();
    Map<CommitState, String> wire =
        Map.of(
            CommitState.PENDING, "pending",
            CommitState.SUCCESS, "success",
            CommitState.FAILURE, "failure",
            CommitState.ERROR, "error");

    for (CommitState state : CommitState.values()) {
      client.setCommitStatus("acme/api", "sha-" + state, "ctx", state, "d", null);
    }

    for (CommitState state : CommitState.values()) {
      verify(
          postRequestedFor(urlPathEqualTo(REPO + "/statuses/sha-" + state))
              .withRequestBody(matchingJsonPath("$.state", equalTo(wire.get(state)))));
    }
  }

  @Test
  void listPullRequestFiles_returnsAllPages() {
    stubFor(get(urlPathEqualTo(REPO + "/pulls/7")).willReturn(okJson(pull(7))));
    String firstPage =
        IntStream.range(0, 100)
            .mapToObj(i -> file("f" + i + ".yaml", i == 0 ? "added" : "modified"))
            .collect(Collectors.joining(",", "[", "]"));
    stubFor(
        get(urlPathEqualTo(REPO + "/pulls/7/files"))
            .withQueryParam("page", equalTo("2"))
            .atPriority(1)
            .willReturn(okJson("[" + file("f100.yaml", "removed") + "]")));
    stubFor(
        get(urlPathEqualTo(REPO + "/pulls/7/files"))
            .willReturn(
                okJson(firstPage)
                    .withHeader(
                        "Link",
                        "<" + base + REPO + "/pulls/7/files?per_page=100&page=2>; rel=\"next\"")));

    List<PullRequestFile> files = client.listPullRequestFiles("acme/api", 7);

    assertThat(files).hasSize(101);
    assertThat(files.getFirst()).isEqualTo(new PullRequestFile("f0.yaml", "added"));
    assertThat(files.getLast()).isEqualTo(new PullRequestFile("f100.yaml", "removed"));
    // The first request is the one without a page parameter.
    verify(
        getRequestedFor(urlPathEqualTo(REPO + "/pulls/7/files"))
            .withQueryParam("per_page", equalTo("100"))
            .withoutQueryParam("page"));
  }

  /** The issue payload, with its URLs pointed at the WireMock server. */
  private void stubIssue(int number) {
    stubFor(
        get(urlPathEqualTo(REPO + "/issues/" + number))
            .willReturn(
                okJson(
                    ("{\"id\":%1$d,\"number\":%1$d,\"title\":\"Preview\",\"state\":\"open\","
                            + "\"url\":\"%2$s%3$s/issues/%1$d\","
                            + "\"comments_url\":\"%2$s%3$s/issues/%1$d/comments\","
                            + "\"user\":{\"login\":\"acme\",\"id\":1}}")
                        .formatted(number, base, REPO))));
  }

  /** Stubs the comments of pull request {@code number} (the issue shares its number). */
  private void stubComments(int number, String... comments) {
    stubFor(
        get(urlPathEqualTo(REPO + "/issues/" + number + "/comments"))
            .willReturn(okJson(list(comments))));
  }

  private void stubStatuses() {
    stubFor(
        post(urlPathMatching(REPO + "/statuses/.*"))
            .willReturn(okJson("{\"id\":1,\"state\":\"success\"}")));
  }

  private String pull(int number) {
    return ("{\"id\":%1$d,\"number\":%1$d,\"title\":\"Preview\",\"state\":\"open\","
            + "\"url\":\"%2$s%3$s/pulls/%1$d\",\"issue_url\":\"%2$s%3$s/issues/%1$d\","
            + "\"head\":{\"ref\":\"feat\",\"sha\":\"abc123\"},\"base\":{\"ref\":\"main\"}}")
        .formatted(number, base, REPO);
  }

  private String comment(long id, String body, String login) {
    return ("{\"id\":%d,\"body\":\"%s\",\"url\":\"%s%s/issues/comments/%d\","
            + "\"user\":{\"login\":\"%s\",\"id\":1}}")
        .formatted(id, body, base, REPO, id, login);
  }

  private static String file(String path, String status) {
    return "{\"filename\":\"" + path + "\",\"status\":\"" + status + "\"}";
  }

  private static String list(String... items) {
    return "[" + String.join(",", items) + "]";
  }

  private GitHubVcsProvider provider(WireMockRuntimeInfo wm, RateLimitListener listener) {
    var props = new GitHubProperties(wm.getHttpBaseUrl(), null, 256);
    return new GitHubVcsProvider(props, token -> "token", listener);
  }

  private static String body(String name) {
    try (var in = GitHubVcsClientCommentsTest.class.getResourceAsStream("/wiremock/" + name)) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
