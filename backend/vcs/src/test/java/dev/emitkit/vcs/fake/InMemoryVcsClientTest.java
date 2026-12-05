package dev.emitkit.vcs.fake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.vcs.CommitState;
import dev.emitkit.vcs.IssueComment;
import dev.emitkit.vcs.PullRequestFile;
import dev.emitkit.vcs.VcsClient;
import dev.emitkit.vcs.VcsOrg;
import dev.emitkit.vcs.contract.VcsClientContractTest;
import dev.emitkit.vcs.error.VcsAuthException;
import dev.emitkit.vcs.error.VcsNotFoundException;
import dev.emitkit.vcs.error.VcsRateLimitException;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class InMemoryVcsClientTest extends VcsClientContractTest {

  private InMemoryVcsClient fake;

  @BeforeEach
  void seed() {
    fake = new InMemoryVcsClient();
    fake.createRepo("acme", "api", false);
    fake.putFile("acme/api", "openapi.yaml", OPENAPI_CONTENT, null, "init", "main");
  }

  @Override
  protected VcsClient client() {
    return fake;
  }

  @Test
  void putFile_nullBranch_isRejectedAndWritesNothing() {
    String sha = fake.file("acme/api", "openapi.yaml").sha();

    assertThatThrownBy(() -> fake.putFile("acme/api", "openapi.yaml", "v2", sha, "m", null))
        .isInstanceOf(NullPointerException.class)
        .hasMessageContaining("branch");
    assertThat(fake.file("acme/api", "openapi.yaml").content()).isEqualTo(OPENAPI_CONTENT);
  }

  @Test
  void failNext_failsOnlyTheNextCall() {
    var error = new VcsRateLimitException("slow down", Instant.parse("2026-11-02T10:00:00Z"));
    fake.failNext(error);

    assertThatThrownBy(() -> fake.listRepos()).isSameAs(error);
    assertThat(fake.listRepos()).hasSize(1);
  }

  @Test
  void failNext_byMethod_failsOnlyThatMethod() {
    var error = new VcsAuthException("bad credentials");
    fake.createBranch("acme/api", "feat", fake.branchHead("acme/api", "main"));
    fake.failNext("openPr", error);

    assertThat(fake.listRepos()).hasSize(1);
    assertThatThrownBy(() -> fake.openPr("acme/api", "feat", "main", "t", "b")).isSameAs(error);
    assertThat(fake.openPr("acme/api", "feat", "main", "t", "b").number()).isEqualTo(1);
  }

  @Test
  void calls_recordsEachCallInOrder_andFiltersByMethod() {
    fake.createBranch("acme/api", "feature", fake.branchHead("acme/api", "main"));
    fake.openPr("acme/api", "feature", "main", "title", "body");
    fake.comment("acme/api", 1, "hello");

    assertThat(fake.calls())
        .containsExactly(
            new InMemoryVcsClient.Call("createRepo", "acme/api"),
            new InMemoryVcsClient.Call("putFile", "acme/api"),
            new InMemoryVcsClient.Call("branchHead", "acme/api"),
            new InMemoryVcsClient.Call("createBranch", "acme/api"),
            new InMemoryVcsClient.Call("openPr", "acme/api"),
            new InMemoryVcsClient.Call("comment", "acme/api"));
    assertThat(fake.calls("openPr")).hasSize(1);
  }

  @Test
  void commitsAndTags_areScopedToTheirRepo() {
    fake.createRepo("acme", "web", false);
    String apiHead = fake.branchHead("acme/api", "main");

    assertThatThrownBy(() -> fake.createBranch("acme/web", "x", apiHead))
        .isInstanceOf(VcsNotFoundException.class);
    assertThatThrownBy(() -> fake.createTag("acme/web", "v1", apiHead))
        .isInstanceOf(VcsNotFoundException.class);
    assertThatThrownBy(() -> fake.getFile("acme/web", "openapi.yaml", apiHead))
        .isInstanceOf(VcsNotFoundException.class);
  }

  @Test
  void inspection_exposesStateWithoutRecordingCalls() {
    String head = fake.branchHead("acme/api", "main");
    fake.createBranch("acme/api", "feat", head);
    fake.openPr("acme/api", "feat", "main", "Add thing", "Body text");
    fake.comment("acme/api", 1, "looks good");
    fake.createTag("acme/api", "v1", head);
    fake.registerWebhook("acme/api", "https://hook", "secret", Set.of("push"));

    assertThat(fake.prs())
        .singleElement()
        .satisfies(pr -> {
          assertThat(pr.head()).isEqualTo("feat");
          assertThat(pr.title()).isEqualTo("Add thing");
          assertThat(pr.body()).isEqualTo("Body text");
        });
    assertThat(fake.comments("acme/api", 1)).containsExactly("looks good");
    assertThat(fake.tags("acme/api")).containsEntry("v1", head);
    assertThat(fake.webhooks("acme/api"))
        .singleElement()
        .satisfies(hook -> assertThat(hook.url()).isEqualTo("https://hook"));
    assertThat(fake.branches("acme/api")).containsExactly("feat", "main");
    assertThat(fake.branches()).containsExactly("feat", "main");
    assertThat(fake.file("acme/api", "openapi.yaml").content()).isEqualTo(OPENAPI_CONTENT);
    assertThat(fake.calls("file")).isEmpty();
  }

  @Test
  void orgs_replacesTheListedOrgs() {
    fake.orgs(new VcsOrg("1", "beta", "Beta", false, VcsOrg.VcsRole.MEMBER));

    assertThat(fake.listOrgs()).extracting(VcsOrg::login).containsExactly("beta");
  }

  @Test
  void inMemory_commitStatuses_recordedInCallOrder() {
    String head = fake.branchHead("acme/api", "main");

    fake.setCommitStatus("acme/api", head, "emitkit/preview", CommitState.PENDING, "d", null);
    fake.setCommitStatus("acme/api", head, "emitkit/preview", CommitState.SUCCESS, "d", "u");

    assertThat(fake.commitStatuses("acme/api", head))
        .containsExactly(CommitState.PENDING, CommitState.SUCCESS);
  }

  @Test
  void inMemory_commentAuthorIsLogin_idsIncrease() {
    openPullRequest();

    fake.comment("acme/api", 1, "first");
    fake.comment("acme/api", 1, "second");

    assertThat(fake.listComments("acme/api", 1))
        .containsExactly(
            new IssueComment(1, "first", InMemoryVcsClient.LOGIN),
            new IssueComment(2, "second", InMemoryVcsClient.LOGIN));
    assertThat(fake.comments("acme/api", 1)).containsExactly("first", "second");
  }

  @Test
  void inMemory_addComment_seedsOtherAuthorWithoutRecordingACall() {
    openPullRequest();

    fake.addComment("acme/api", 1, "mallory", "hi");

    assertThat(fake.listComments("acme/api", 1))
        .containsExactly(new IssueComment(1, "hi", "mallory"));
    assertThat(fake.calls("comment")).isEmpty();
  }

  @Test
  void inMemory_updateComment_replacesOnlyThatComment() {
    openPullRequest();
    fake.comment("acme/api", 1, "old");
    fake.addComment("acme/api", 1, "mallory", "other");

    fake.updateComment("acme/api", 1, 1L, "new");

    assertThat(fake.listComments("acme/api", 1))
        .containsExactly(
            new IssueComment(1, "new", InMemoryVcsClient.LOGIN),
            new IssueComment(2, "other", "mallory"));
  }

  @Test
  void inMemory_updateComment_unknownPrOrComment_throwsNotFound() {
    openPullRequest();
    fake.comment("acme/api", 1, "old");

    assertThatThrownBy(() -> fake.updateComment("acme/api", 1, 99L, "x"))
        .isInstanceOf(VcsNotFoundException.class);
    assertThatThrownBy(() -> fake.updateComment("acme/api", 5, 1L, "x"))
        .isInstanceOf(VcsNotFoundException.class);
  }

  @Test
  void inMemory_listComments_unknownPr_throwsNotFound() {
    openPullRequest();

    assertThatThrownBy(() -> fake.listComments("acme/api", 5))
        .isInstanceOf(VcsNotFoundException.class);
  }

  @Test
  void inMemory_failNextOnNewMethods_throws() {
    openPullRequest();
    var error = new VcsAuthException("bad credentials");

    fake.failNext("listComments", error);
    assertThatThrownBy(() -> fake.listComments("acme/api", 1)).isSameAs(error);
    fake.failNext("updateComment", error);
    assertThatThrownBy(() -> fake.updateComment("acme/api", 1, 1L, "x")).isSameAs(error);
    fake.failNext("setCommitStatus", error);
    assertThatThrownBy(
            () -> fake.setCommitStatus("acme/api", "sha", "ctx", CommitState.ERROR, "d", null))
        .isSameAs(error);
    fake.failNext("listPullRequestFiles", error);
    assertThatThrownBy(() -> fake.listPullRequestFiles("acme/api", 1)).isSameAs(error);
  }

  @Test
  void inMemory_pullRequestFiles_seededPerPr_unseededIsEmpty() {
    openPullRequest();
    var files = List.of(new PullRequestFile("openapi.yaml", "modified"));

    fake.setPullRequestFiles("acme/api", 1, files);

    assertThat(fake.listPullRequestFiles("acme/api", 1)).isEqualTo(files);
    assertThat(fake.listPullRequestFiles("acme/api", 2)).isEmpty();
  }

  private void openPullRequest() {
    fake.createBranch("acme/api", "feat", fake.branchHead("acme/api", "main"));
    fake.openPr("acme/api", "feat", "main", "title", "body");
  }
}
