package dev.emitkit.api.webhooks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RabbitTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.GenerationRunRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.OutboxEventRepository;
import dev.emitkit.domain.OutputKind;
import dev.emitkit.domain.OutputMode;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectConfig;
import dev.emitkit.domain.ProjectConfigRepository;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.RunTrigger;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import dev.emitkit.domain.VersionStrategy;
import dev.emitkit.vcs.VcsProvider;
import dev.emitkit.vcs.fake.InMemoryVcsClient;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * NTF-02: a merge that creates a version tag emits one ReleaseTagged per tag the VCS created. Calls
 * the merge-tag handler directly, the way the webhook dispatcher does; the VCS is an in-memory
 * fake.
 */
@SpringBootTest(
    properties = {
      "emitkit.vault.cipher=local",
      GitHubTestCredentials.CLIENT_ID,
      GitHubTestCredentials.CLIENT_SECRET
    })
@Import({RedisTestConfig.class, PostgresTestConfig.class, RabbitTestConfig.class})
class NTF02ReleaseTaggedIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String VERSION = "1.2.0";
  private static final String SPEC_PATH = "openapi.yaml";
  private static final int PR_NUMBER = 42;

  /** A project with a webhook run at {@link #VERSION}, and the repository its tags go to. */
  private record Release(Project project, GenerationRun run, String repo) {}

  @Autowired private MergeTagHandler mergeTag;
  @Autowired private OrganizationRepository organizations;
  @Autowired private UserRepository users;
  @Autowired private ProjectRepository projects;
  @Autowired private ProjectConfigRepository configs;
  @Autowired private GenerationRunRepository runs;
  @Autowired private OutboxEventRepository outbox;

  @MockitoBean private VcsProvider vcsProvider;

  private InMemoryVcsClient vcs;

  @BeforeEach
  void fakeVcs() {
    vcs = new InMemoryVcsClient();
    when(vcsProvider.forProject(anyString())).thenReturn(vcs);
  }

  @AfterEach
  void cleanOutbox() {
    outbox.deleteAll();
  }

  @Test
  void createTagReturnsTrue_publishesReleaseTagged() {
    Release release = release(List.of(OutputKind.SDK));
    String merge = commit(release.repo());

    assertThat(deliverMerge(release, merge).status()).isEqualTo("tagged");

    assertReleases(release, merge, "sdk/v" + VERSION);
  }

  @Test
  void mcpOutput_twoTagsCreated_publishesTwoEvents() {
    Release release = release(List.of(OutputKind.SDK, OutputKind.MCP));
    String merge = commit(release.repo());

    assertThat(deliverMerge(release, merge).status()).isEqualTo("tagged");

    assertReleases(release, merge, "sdk/v" + VERSION, "mcp/v" + VERSION);
  }

  @Test
  void createTagReturnsFalse_publishesNothing() {
    Release release = release(List.of(OutputKind.SDK));
    String earlier = commit(release.repo());
    vcs.createTag(release.repo(), "sdk/v" + VERSION, earlier);
    String merge = commit(release.repo());

    assertThat(deliverMerge(release, merge).reason()).isEqualTo("tag-exists");

    assertReleases(release, merge);
  }

  /** A project in a new organization, with its repository in the fake VCS and a webhook run. */
  private Release release(List<OutputKind> outputs) {
    String slug = UUID.randomUUID().toString();
    String repo = "acme/widgets-" + slug;
    vcs.createRepo("acme", "widgets-" + slug, false);
    Organization org =
        organizations.save(new Organization(null, null, slug, slug, slug, false, null));
    User creator =
        users.save(
            new User(
                null,
                ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE),
                "user-" + slug,
                null,
                null,
                "https://avatars.example.com/u/" + slug));
    Project project =
        projects.save(
            new Project(
                null, org.getId(), repo, SPEC_PATH, "main", OutputMode.APPEND, creator.getId()));
    ProjectConfig config =
        new ProjectConfig(null, project.getId(), 1, VersionStrategy.SPEC_VERSION, creator.getId());
    config.setOutputs(outputs);
    configs.save(config);
    GenerationRun run =
        new GenerationRun(null, project.getId(), config.getId(), RunTrigger.WEBHOOK, false, null);
    run.setSdkVersion(VERSION);
    return new Release(project, runs.save(run), repo);
  }

  /** A commit on the repository's default branch, which the fake returns as its sha. */
  private String commit(String repo) {
    String message = "commit " + UUID.randomUUID();
    return vcs.putFile(repo, "file-" + UUID.randomUUID() + ".txt", message, null, message, "main")
        .sha();
  }

  /** Delivers the pull_request that merged the run's branch at {@code sha} to the handler. */
  private WebhookOutcome deliverMerge(Release release, String sha) {
    JsonNode payload =
        JSON.valueToTree(
            Map.of(
                "action", "closed",
                "repository", Map.of("full_name", release.repo()),
                "pull_request",
                    Map.of(
                        "merged",
                        true,
                        "number",
                        PR_NUMBER,
                        "merge_commit_sha",
                        sha,
                        "head",
                        Map.of("ref", "emitkit/run-" + release.run().getId()))));
    return mergeTag.handle(
        release.project(), new WebhookEvent("pull_request", UUID.randomUUID().toString(), payload));
  }

  /** Asserts the project's ReleaseTagged events are exactly one per tag, each at the merge. */
  private void assertReleases(Release release, String merge, String... tags) {
    List<JsonNode> events = releaseEvents(release.project());
    assertThat(events)
        .extracting(data -> data.get("tag").asString())
        .containsExactlyInAnyOrder(tags);
    for (JsonNode data : events) {
      assertThat(data.get("commitSha").asString()).isEqualTo(merge);
      assertThat(data.get("prNumber").asInt()).isEqualTo(PR_NUMBER);
      assertThat(data.get("repoFullName").asString()).isEqualTo(release.repo());
    }
  }

  /** The data nodes of the ReleaseTagged events in the outbox for {@code project}. */
  private List<JsonNode> releaseEvents(Project project) {
    return outbox.findAll().stream()
        .filter(row -> "ReleaseTagged".equals(row.getType()))
        .map(row -> JSON.readTree(row.getPayload()).get("data"))
        .filter(data -> project.getId().equals(data.get("projectId").asString()))
        .toList();
  }
}
