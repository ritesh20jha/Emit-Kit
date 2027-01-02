package dev.emitkit.worker.steps;

import static dev.emitkit.common.flags.FeatureFlag.TEMPLATE_OVERRIDES;
import static dev.emitkit.domain.StepName.COMMIT_OUTPUT;
import static dev.emitkit.domain.StepName.FETCH_SPEC;
import static dev.emitkit.domain.StepName.PARSE_SPEC;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.emitkit.common.error.TransientException;
import dev.emitkit.domain.DomainEventPublisher;
import dev.emitkit.domain.FeatureFlags;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.GenerationRunRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.OutputMode;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectConfig;
import dev.emitkit.domain.ProjectConfigRepository;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.RunEvents;
import dev.emitkit.domain.RunStatus;
import dev.emitkit.domain.RunTrigger;
import dev.emitkit.domain.SpecSnapshot;
import dev.emitkit.domain.SpecSnapshotRepository;
import dev.emitkit.domain.SpecSourceRepository;
import dev.emitkit.domain.StepName;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import dev.emitkit.domain.VersionStrategy;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.ApiModelJson;
import dev.emitkit.spec.model.ObjectSchema;
import dev.emitkit.spec.parse.ParseResult;
import dev.emitkit.spec.parse.SpecParser;
import dev.emitkit.vcs.CommitFile;
import dev.emitkit.vcs.VcsClient;
import dev.emitkit.vcs.VcsProvider;
import dev.emitkit.vcs.VcsProviderId;
import dev.emitkit.vcs.WebhookVerifier;
import dev.emitkit.vcs.error.VcsAuthException;
import dev.emitkit.vcs.error.VcsNotFoundException;
import dev.emitkit.vcs.error.VcsServerException;
import dev.emitkit.vcs.fake.InMemoryVcsClient;
import dev.emitkit.vcs.ratelimit.RateLimitPolicy;
import dev.emitkit.worker.pipeline.CancellationRegistry;
import dev.emitkit.worker.pipeline.CancelledException;
import dev.emitkit.worker.pipeline.PipelineRunner;
import dev.emitkit.worker.pipeline.PipelineStep;
import dev.emitkit.worker.pipeline.RunContext;
import dev.emitkit.worker.pipeline.RunLogger;
import dev.emitkit.worker.pipeline.StepOutputs;
import dev.emitkit.worker.pipeline.StepResult;
import dev.emitkit.worker.pipeline.StepTimings;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * FETCH_SPEC and PARSE_SPEC run through the real {@link PipelineRunner} against PostgreSQL 18 and
 * an in-memory VCS. The other nine steps are scripted no-ops.
 */
@SpringBootTest(
    classes = WRK03FetchParseTest.TestApp.class,
    properties = {
      "spring.jpa.hibernate.ddl-auto=validate",
      "spring.flyway.enabled=true",
      "emitkit.vault.cipher=local"
    })
@Testcontainers
class WRK03FetchParseTest {

  private static final String BRANCH = "main";
  private static final String SPEC_PATH = "openapi.yaml";
  private static final String REVOKED =
      "The project creator's GitHub access no longer works. An admin must re-link the project.";
  private static final String SPEC =
      """
      openapi: 3.0.3
      info:
        title: Pets
        version: 1.0.0
      paths:
        /pets:
          get:
            operationId: listPets
            responses:
              '200':
                description: ok
      """;

  /** Object schema whose property names are neither alphabetical nor sorted by length. */
  private static final String BOOKS =
      """
      openapi: 3.1.0
      info:
        title: Bookshelf
        version: 2.0.0
      paths:
        /books:
          get:
            operationId: listBooks
            responses:
              '200':
                description: ok
      components:
        schemas:
          Book:
            type: object
            properties:
              title:
                type: string
              subtitle:
                type: string
              authorIds:
                type: array
                items:
                  type: string
              genre:
                type: string
              isbn:
                type: string
              pageCount:
                type: integer
              price:
                type: number
              keywords:
                type: array
                items:
                  type: string
              class:
                type: string
              default:
                type: string
              import:
                type: string
              format:
                type: string
      """;

  private static final List<String> BOOK_PROPERTIES =
      List.of(
          "title",
          "subtitle",
          "authorIds",
          "genre",
          "isbn",
          "pageCount",
          "price",
          "keywords",
          "class",
          "default",
          "import",
          "format");
  private static final String TS_CLIENT = ".emitkit/templates/typescript-sdk/client.ts.mustache";
  private static final String CURL = ".emitkit/templates/docs/examples/curl.mustache";
  private static final AtomicLong SEQUENCE = new AtomicLong();

  @Container @ServiceConnection
  static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.6-alpine");

  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository orgs;
  @Autowired private ProjectRepository projects;
  @Autowired private ProjectConfigRepository configs;
  @Autowired private SpecSourceRepository specSources;
  @Autowired private GenerationRunRepository runs;
  @Autowired private SpecSnapshotRepository snapshots;
  @Autowired private PlatformTransactionManager transactions;
  @Autowired private JdbcTemplate jdbc;

  private final InMemoryVcsClient vcs = new InMemoryVcsClient();
  private final RunLogger log = mock(RunLogger.class);
  private VcsClient projectClient;
  private CancellationRegistry cancellation;
  private FetchOutput fetchSeenByCommit;

  /** What the TEMPLATE_OVERRIDES flag answers for the test's organization. */
  private boolean templatesOn;

  private User creator;
  private Organization org;
  private String repo;
  private String projectId;
  private String configId;
  private String runId;

  @BeforeEach
  void seedCreatorAndRepo() {
    long n = SEQUENCE.incrementAndGet();
    creator =
        users.saveAndFlush(
            new User(null, n, "user" + n, "User " + n, "user" + n + "@example.com", "https://a"));
    org =
        orgs.saveAndFlush(
            new Organization(null, "github", "org-" + n, "org" + n, "Org " + n, false, null));
    repo = "acme/api-" + n;
    vcs.createRepo("acme", "api-" + n, false);
    projectClient = vcs;
  }

  @Test
  void tooLarge_failsSpecTooLarge() {
    queueRun(repo, SPEC_PATH);
    // "é" is two bytes in UTF-8, so the content is over 2 MB in bytes though it has fewer chars.
    String head = commit(SPEC_PATH, "é".repeat(1024 * 1024 + 1));

    runner().run(runId);

    GenerationRun run = reload();
    assertFailed(run, "SPEC_TOO_LARGE", "spec is larger than 2 MB");
    assertThat(run.getCommitSha()).isEqualTo(head);
  }

  @Test
  void badRepoName_failsSpecNotFound() {
    queueRun("not a repo", SPEC_PATH);

    runner().run(runId);

    assertFailed(reload(), "SPEC_NOT_FOUND", "invalid repository name: not a repo");
    // The name is rejected before any read of the provider.
    assertThat(vcs.calls("branchHead")).isEmpty();
    assertThat(vcs.calls("getFile")).isEmpty();
  }

  @Test
  void missingFile_failsSpecNotFound() {
    queueRun(repo, "missing.yaml");
    commit(SPEC_PATH, SPEC);

    runner().run(runId);

    assertFailed(reload(), "SPEC_NOT_FOUND", "spec not found: missing.yaml on " + BRANCH);
  }

  @Test
  void revokedToken_failsWithVcsAuth_noRetry() {
    queueRun(repo, SPEC_PATH);
    commit(SPEC_PATH, SPEC);
    vcs.failNext(new VcsAuthException("bad credentials"));
    PipelineRunner runner = runner();

    // The VCS_AUTH failure ends the run in the runner's own write. Nothing is rethrown for retry.
    assertThatCode(() -> runner.run(runId)).doesNotThrowAnyException();

    GenerationRun run = reload();
    assertFailed(run, "VCS_AUTH", REVOKED);
    assertThat(run.getCurrentStep()).isEqualTo(FETCH_SPEC);
  }

  @Test
  void serverError_isTransient() {
    queueRun(repo, SPEC_PATH);
    commit(SPEC_PATH, SPEC);
    vcs.failNext(new VcsServerException("GitHub returned 502"));
    PipelineRunner runner = runner();

    assertThatThrownBy(() -> runner.run(runId))
        .isInstanceOf(VcsServerException.class)
        .isInstanceOf(TransientException.class);

    GenerationRun run = reload();
    assertThat(run.getStatus()).isEqualTo(RunStatus.RUNNING);
    assertThat(run.getFailureCode()).isNull();
    assertThat(run.getCurrentStep()).isEqualTo(FETCH_SPEC);
    assertThat(StepOutputs.read(run.getStepOutputs(), FETCH_SPEC, Map.class)).isEmpty();
  }

  @Test
  void snapshotReusedWhenHashMatches() {
    queueRun(repo, SPEC_PATH);
    commit(SPEC_PATH, SPEC);
    String hash = new SpecParser().parse(SPEC).contentHash();
    // A stored snapshot with the same hash. Its parsed columns are marked, so the repair shows.
    SpecSnapshot stored =
        snapshots.saveAndFlush(
            new SpecSnapshot(null, projectId, hash, SPEC, "{}", "stored-marker"));

    runner().run(runId);

    GenerationRun run = reload();
    assertThat(run.getSpecSnapshotId()).isEqualTo(stored.getId());
    assertThat(snapshots.findByProjectIdOrderByCreatedAtDesc(projectId)).hasSize(1);
    // The row is reused and repaired from this run's parse of the same content.
    SpecSnapshot repaired = snapshots.findById(stored.getId()).orElseThrow();
    assertThat(repaired.getInfoVersion()).isEqualTo("1.0.0");
    assertThat(repaired.getApiModel())
        .isEqualTo(ApiModelJson.toJson(new SpecParser().parse(SPEC).model()));
    assertThat(repaired.getRawContent()).isEqualTo(SPEC);
    assertThat(StepOutputs.read(run.getStepOutputs(), PARSE_SPEC, Map.class))
        .hasValue(Map.of("snapshotId", stored.getId()));
  }

  @Test
  void lostAccess_branchHeadNotFound_failsSpecNotFoundWithAccessMessage() {
    queueRun(repo, SPEC_PATH);
    commit(SPEC_PATH, SPEC);
    // GitHub answers 404 to a token that can no longer see a private repo.
    vcs.failNext("branchHead", new VcsNotFoundException("repo not found: " + repo));

    runner().run(runId);

    assertFailed(
        reload(),
        "SPEC_NOT_FOUND",
        "repository "
            + repo
            + " or branch "
            + BRANCH
            + " was not found, or the project creator can no longer access it. "
            + "An admin must re-link the project.");
    assertThat(vcs.calls("getFile")).isEmpty();
  }

  @Test
  void invalidSpec_failsSpecInvalid_andTrimsTheContent() {
    queueRun(repo, SPEC_PATH);
    String head = commit(SPEC_PATH, unresolvedRefs(7));

    runner().run(runId);

    // Seven unresolved refs are found, and only the first five are reported.
    String first5 =
        IntStream.range(0, 5)
            .mapToObj(i -> "unresolved $ref: #/components/schemas/Missing" + i)
            .collect(Collectors.joining("; "));
    GenerationRun run = reload();
    assertFailed(run, "SPEC_INVALID", first5);
    // A failed run is never resumed, so the spec text is not kept in its step outputs.
    assertThat(StepOutputs.read(run.getStepOutputs(), FETCH_SPEC, Map.class))
        .hasValue(Map.of("commitSha", head, "templateOverrides", Map.of()));
  }

  @Test
  void storedSnapshotWithScrambledKeyOrder_isRepairedByNextRun() {
    queueRun(repo, SPEC_PATH);
    commit(SPEC_PATH, BOOKS);
    ParseResult parsed = new SpecParser().parse(BOOKS);
    String fresh = ApiModelJson.toJson(parsed.model());
    SpecSnapshot stored =
        snapshots.saveAndFlush(
            new SpecSnapshot(null, projectId, parsed.contentHash(), BOOKS, fresh, "stored-marker"));
    // Rows written while the column was jsonb hold the keys in jsonb's order. Reproduce that.
    jdbc.update(
        "update spec_snapshots set api_model = cast(cast(? as jsonb) as json) where id = ?",
        fresh,
        stored.getId());
    assertThat(bookProperties(snapshots.findById(stored.getId()).orElseThrow().getApiModel()))
        .isNotEqualTo(BOOK_PROPERTIES);

    runner().run(runId);

    GenerationRun run = reload();
    assertThat(run.getCurrentStep()).isEqualTo(StepName.FINALIZE);
    assertThat(run.getSpecSnapshotId()).isEqualTo(stored.getId());
    assertThat(snapshots.findByProjectIdOrderByCreatedAtDesc(projectId)).hasSize(1);
    SpecSnapshot after = snapshots.findById(stored.getId()).orElseThrow();
    assertThat(after.getApiModel()).isEqualTo(fresh);
    assertThat(bookProperties(after.getApiModel())).isEqualTo(BOOK_PROPERTIES);
    // The model the diff step reads back is the one a fresh parse gives.
    ApiModel repairedModel = ApiModelJson.fromJson(after.getApiModel());
    assertThat(repairedModel).isEqualTo(parsed.model());
    assertThat(after.getInfoVersion()).isEqualTo("2.0.0");
    assertThat(after.getRawContent()).isEqualTo(BOOKS);
    assertThat(after.getContentHash()).isEqualTo(parsed.contentHash());
  }

  @Test
  void resumeWithoutContent_reusesStoredSnapshot_withoutFetchingOrParsing() {
    // The crash-resume state: the snapshot is stored, the run points at it, and the FETCH output
    // has been trimmed to its commit. PARSE_SPEC has no output yet.
    queueRun(repo, SPEC_PATH);
    String head = commit(SPEC_PATH, SPEC);
    SpecSnapshot stored =
        snapshots.saveAndFlush(
            new SpecSnapshot(
                null,
                projectId,
                new SpecParser().parse(SPEC).contentHash(),
                SPEC,
                "{}",
                "stored-marker"));
    GenerationRun row = reload();
    row.setCommitSha(head);
    row.setSpecSnapshotId(stored.getId());
    row.setStepOutputs(
        StepOutputs.with(row.getStepOutputs(), FETCH_SPEC, Map.of("commitSha", head)));
    runs.saveAndFlush(row);
    int callsBefore = vcs.calls().size();

    runner().run(runId);

    assertThat(vcs.calls()).hasSize(callsBefore);
    GenerationRun run = reload();
    assertThat(run.getSpecSnapshotId()).isEqualTo(stored.getId());
    assertThat(StepOutputs.read(run.getStepOutputs(), PARSE_SPEC, Map.class))
        .hasValue(Map.of("snapshotId", stored.getId()));
    assertThat(snapshots.findByProjectIdOrderByCreatedAtDesc(projectId)).hasSize(1);
    assertThat(run.getCurrentStep()).isEqualTo(StepName.FINALIZE);
  }

  @Test
  void concurrentRunsWithSameContent_shareOneSnapshot() throws Exception {
    queueRun(repo, SPEC_PATH);
    commit(SPEC_PATH, SPEC);
    String otherRunId = queueAnotherRun();
    // Both runs look up the hash and find nothing before either one inserts. The barrier holds
    // each insert until the other run has done its lookup, so the race is forced, not timed.
    CyclicBarrier bothLookedUp = new CyclicBarrier(2);
    AtomicInteger inserts = new AtomicInteger();
    PipelineRunner runner = runner(racingSnapshots(bothLookedUp, inserts));

    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<?> first = pool.submit(() -> runner.run(runId));
      Future<?> second = pool.submit(() -> runner.run(otherRunId));
      first.get(60, TimeUnit.SECONDS);
      second.get(60, TimeUnit.SECONDS);
    } finally {
      pool.shutdownNow();
    }

    String snapshotId =
        snapshots
            .findByProjectIdAndContentHash(projectId, new SpecParser().parse(SPEC).contentHash())
            .orElseThrow()
            .getId();
    assertThat(snapshots.findByProjectIdOrderByCreatedAtDesc(projectId)).hasSize(1);
    assertThat(reload(runId).getSpecSnapshotId()).isEqualTo(snapshotId);
    assertThat(reload(otherRunId).getSpecSnapshotId()).isEqualTo(snapshotId);
    // Both runs inserted, so the second insert lost the race and was retried.
    assertThat(inserts.get()).isEqualTo(2);
    assertThat(reload(runId).getStatus()).isEqualTo(RunStatus.RUNNING);
    assertThat(reload(otherRunId).getStatus()).isEqualTo(RunStatus.RUNNING);
  }

  @Test
  void fetchAndParse_storeSnapshot_andKeepTheCommitAndOverridesInFetchOutput() {
    queueRun(repo, SPEC_PATH);
    String head = commit(SPEC_PATH, SPEC);

    runner().run(runId);

    GenerationRun run = reload();
    assertThat(run.getCommitSha()).isEqualTo(head);
    assertThat(StepOutputs.read(run.getStepOutputs(), FETCH_SPEC, Map.class))
        .hasValue(Map.of("commitSha", head, "templateOverrides", Map.of()));
    SpecSnapshot snapshot = snapshots.findById(run.getSpecSnapshotId()).orElseThrow();
    assertThat(snapshot.getContentHash()).isEqualTo(new SpecParser().parse(SPEC).contentHash());
    assertThat(snapshot.getRawContent()).isEqualTo(SPEC);
    assertThat(snapshot.getInfoVersion()).isEqualTo("1.0.0");
    assertThat(ApiModelJson.fromJson(snapshot.getApiModel()).info().title()).isEqualTo("Pets");
    assertThat(StepOutputs.read(run.getStepOutputs(), PARSE_SPEC, Map.class))
        .hasValue(Map.of("snapshotId", snapshot.getId()));
    assertThat(run.getCurrentStep()).isEqualTo(StepName.FINALIZE);
  }

  @Test
  void flagOff_fetchesNoTemplates() {
    queueRun(repo, SPEC_PATH);
    commit(SPEC_PATH, SPEC);
    commit(TS_CLIENT, "client");

    runner().run(runId);

    assertThat(vcs.calls("listBlobShas")).isEmpty();
    assertThat(templateOverridesOf(reload())).isEmpty();
    assertThat(reload().getCurrentStep()).isEqualTo(StepName.FINALIZE);
  }

  @Test
  void flagOn_fetchesOnlyOverridePathsAtTheRunCommit() {
    templatesOn = true;
    queueRun(repo, SPEC_PATH);
    commitFiles(
        Map.of(
            SPEC_PATH,
            SPEC,
            TS_CLIENT,
            "A",
            CURL,
            "B",
            ".emitkit/templates/README.md",
            "C",
            ".emitkit/templates/x/y.md",
            "D"));

    runner().run(runId);

    assertThat(reload().getCurrentStep()).isEqualTo(StepName.FINALIZE);
    assertThat(fetchedTemplates()).isEqualTo(Map.of(TS_CLIENT, "A", CURL, "B"));
    verify(log).warn(contains(".emitkit/templates/README.md"));
    verify(log).warn(contains(".emitkit/templates/x/y.md"));
    verify(log, times(2)).warn(anyString());
  }

  @Test
  void templatesAreReadAtTheRunCommit_notTheBranchHead() {
    templatesOn = true;
    queueRun(repo, SPEC_PATH);
    commitFiles(Map.of(SPEC_PATH, SPEC, TS_CLIENT, "old"));
    // The branch moves after the listing and before the template is read.
    projectClient = branchMovesAfterListing(TS_CLIENT, "new");

    runner().run(runId);

    assertThat(fetchedTemplates()).isEqualTo(Map.of(TS_CLIENT, "old"));
    assertThat(vcs.file(repo, TS_CLIENT).content()).isEqualTo("new");
  }

  @Test
  void over200Files_failsTemplateLimit() {
    templatesOn = true;
    queueRun(repo, SPEC_PATH);
    Map<String, String> files = new HashMap<>();
    files.put(SPEC_PATH, SPEC);
    for (int i = 0; i < 201; i++) {
      files.put(".emitkit/templates/typescript-sdk/t" + i + ".mustache", "x");
    }
    commitFiles(files);

    runner().run(runId);

    assertFailed(
        reload(), "TEMPLATE_LIMIT", "more than 200 template files under .emitkit/templates");
    // The count is checked on the listing, so only the spec was read.
    assertThat(vcs.calls("getFile")).hasSize(1);
  }

  @Test
  void over1MbTotal_failsTemplateLimit_andStopsReading() {
    templatesOn = true;
    queueRun(repo, SPEC_PATH);
    String big = "a".repeat(600 * 1024);
    commitFiles(
        Map.of(
            SPEC_PATH,
            SPEC,
            ".emitkit/templates/typescript-sdk/a.mustache",
            big,
            ".emitkit/templates/typescript-sdk/b.mustache",
            big,
            ".emitkit/templates/typescript-sdk/c.mustache",
            big));

    runner().run(runId);

    assertFailed(reload(), "TEMPLATE_LIMIT", "template files exceed 1 MB");
    // The spec, then a and b. The total passes the limit on b, so c is never read.
    assertThat(vcs.calls("getFile")).hasSize(3);
  }

  @Test
  void exactly200Files_and1MiB_isAccepted() {
    templatesOn = true;
    queueRun(repo, SPEC_PATH);
    // 199 files of 5243 bytes and one of 5219 bytes make exactly 1 MiB.
    Map<String, String> files = new HashMap<>();
    files.put(SPEC_PATH, SPEC);
    for (int i = 0; i < 200; i++) {
      files.put(
          ".emitkit/templates/typescript-sdk/t" + i + ".mustache",
          "a".repeat(i == 0 ? 5219 : 5243));
    }
    commitFiles(files);

    runner().run(runId);

    GenerationRun run = reload();
    assertThat(run.getCurrentStep()).isEqualTo(StepName.FINALIZE);
    assertThat(fetchedTemplates()).hasSize(200);
  }

  @Test
  void overridesAreDroppedAfterAFailedParse() {
    templatesOn = true;
    queueRun(repo, SPEC_PATH);
    String head = commitFiles(Map.of(SPEC_PATH, unresolvedRefs(1), TS_CLIENT, "A"));

    runner().run(runId);

    GenerationRun run = reload();
    assertThat(run.getStatus()).isEqualTo(RunStatus.FAILED);
    assertThat(run.getFailureCode()).isEqualTo("SPEC_INVALID");
    // The failed run is never resumed, so its template contents are not kept; the commit is.
    assertThat(templateOverridesOf(run)).isEmpty();
    assertThat(StepOutputs.read(run.getStepOutputs(), FETCH_SPEC, Map.class))
        .hasValue(Map.of("commitSha", head, "templateOverrides", Map.of()));
  }

  @Test
  void overridesAreListedAtTheRunCommit_notTheBranchName() {
    templatesOn = true;
    queueRun(repo, SPEC_PATH);
    String head = commitFiles(Map.of(SPEC_PATH, SPEC, TS_CLIENT, "A"));
    List<Object[]> listings = new ArrayList<>();
    projectClient =
        (VcsClient)
            Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {VcsClient.class},
                (proxy, method, args) -> {
                  if (method.getName().equals("listBlobShas")) {
                    listings.add(args.clone());
                  }
                  try {
                    return method.invoke(vcs, args);
                  } catch (InvocationTargetException e) {
                    throw e.getCause();
                  }
                });

    runner().run(runId);

    assertThat(listings)
        .singleElement()
        .satisfies(args -> assertThat(args).containsExactly(repo, head, ".emitkit/templates/"));
  }

  @Test
  void cancelAfterTheFirstTemplateRead_stopsReadingTheRest() {
    templatesOn = true;
    queueRun(repo, SPEC_PATH);
    commitFiles(
        Map.of(
            SPEC_PATH,
            SPEC,
            ".emitkit/templates/typescript-sdk/a.mustache",
            "A",
            ".emitkit/templates/typescript-sdk/b.mustache",
            "B"));
    projectClient =
        (VcsClient)
            Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {VcsClient.class},
                (proxy, method, args) -> {
                  try {
                    Object result = method.invoke(vcs, args);
                    if (method.getName().equals("getFile")
                        && args[1].toString().startsWith(".emitkit/templates/")) {
                      cancellation.add(runId);
                    }
                    return result;
                  } catch (InvocationTargetException e) {
                    throw e.getCause();
                  }
                });

    assertThatThrownBy(() -> runner().run(runId)).isInstanceOf(CancelledException.class);

    // The spec and a are read. The cancel after a stops the read of b.
    assertThat(vcs.calls("getFile")).hasSize(2);
  }

  @Test
  void templateWithNul_isSkippedWithWarn() {
    templatesOn = true;
    queueRun(repo, SPEC_PATH);
    commitFiles(Map.of(SPEC_PATH, SPEC, TS_CLIENT, "A\u0000B", CURL, "B"));

    runner().run(runId);

    // Postgres jsonb cannot store U+0000, so the file is not kept. The run still completes.
    assertThat(reload().getCurrentStep()).isEqualTo(StepName.FINALIZE);
    assertThat(fetchedTemplates()).isEqualTo(Map.of(CURL, "B"));
    verify(log).warn(contains(TS_CLIENT));
    verify(log, times(1)).warn(anyString());
  }

  @Test
  void twoArgFetchOutput_hasEmptyTemplateMap() {
    assertThat(new FetchOutput("sha", "x").templateOverrides()).isEmpty();
    assertThat(new FetchOutput("sha", "x", null).templateOverrides()).isEmpty();
  }

  /**
   * The template overrides FETCH_SPEC held when COMMIT_OUTPUT ran. A finished run has none, since
   * the pipeline drops them once COMMIT_OUTPUT is saved.
   */
  private Map<String, String> fetchedTemplates() {
    return fetchSeenByCommit.templateOverrides();
  }

  /** The template overrides FETCH_SPEC saved on a run. */
  private static Map<String, String> templateOverridesOf(GenerationRun run) {
    return StepOutputs.read(run.getStepOutputs(), FETCH_SPEC, FetchOutput.class)
        .orElseThrow()
        .templateOverrides();
  }

  /** A VCS whose branch gets {@code content} at {@code path} right after the listing. */
  private VcsClient branchMovesAfterListing(String path, String content) {
    return (VcsClient)
        Proxy.newProxyInstance(
            getClass().getClassLoader(),
            new Class<?>[] {VcsClient.class},
            (proxy, method, args) -> {
              try {
                Object result = method.invoke(vcs, args);
                if (method.getName().equals("listBlobShas")) {
                  commit(path, content);
                }
                return result;
              } catch (InvocationTargetException e) {
                throw e.getCause();
              }
            });
  }

  /** The property names of the Book schema, in the order the stored document lists them. */
  private static List<String> bookProperties(String apiModel) {
    return ((ObjectSchema) ApiModelJson.fromJson(apiModel).schemas().get("Book"))
        .properties().keySet().stream().toList();
  }

  /** Creates a project on {@code repoFullName} and a queued run for it. */
  private void queueRun(String repoFullName, String specPath) {
    Project project =
        projects.saveAndFlush(
            new Project(
                null,
                org.getId(),
                repoFullName,
                specPath,
                BRANCH,
                OutputMode.APPEND,
                creator.getId()));
    ProjectConfig config =
        configs.saveAndFlush(
            new ProjectConfig(
                null, project.getId(), 1, VersionStrategy.EMITKIT_MANAGED, creator.getId()));
    projectId = project.getId();
    configId = config.getId();
    runId = queueAnotherRun();
  }

  /** Queues one more run of the project queued by {@link #queueRun}, and returns its id. */
  private String queueAnotherRun() {
    return runs.saveAndFlush(
            new GenerationRun(
                null,
                projectId,
                configId,
                RunTrigger.MANUAL,
                false,
                Instant.parse("2026-11-01T10:00:00Z")))
        .getId();
  }

  /** Commits one file on the default branch of the test repo and returns the new head sha. */
  private String commit(String path, String content) {
    return vcs.commitTree(repo, BRANCH, List.of(new CommitFile(path, content)), "test").sha();
  }

  /** Commits several files on the default branch of the test repo, in one commit. */
  private String commitFiles(Map<String, String> files) {
    List<CommitFile> commitFiles =
        files.entrySet().stream().map(e -> new CommitFile(e.getKey(), e.getValue())).toList();
    return vcs.commitTree(repo, BRANCH, commitFiles, "test").sha();
  }

  /** A runner with the two real steps and scripted no-op steps for the other nine. */
  private PipelineRunner runner() {
    return runner(snapshots);
  }

  private PipelineRunner runner(SpecSnapshotRepository snapshotRepo) {
    cancellation = new CancellationRegistry(runs);
    FeatureFlags flags = mock(FeatureFlags.class);
    when(flags.isEnabled(TEMPLATE_OVERRIDES, org.getId())).thenAnswer(call -> templatesOn);
    List<PipelineStep> steps = new ArrayList<>();
    steps.add(new FetchSpecStep(runs, transactions, flags));
    steps.add(new ParseSpecStep(runs, snapshotRepo, transactions));
    for (StepName name : StepName.values()) {
      if (name == COMMIT_OUTPUT) {
        steps.add(commitRecordingFetch());
      } else if (name != FETCH_SPEC && name != PARSE_SPEC) {
        steps.add(noOp(name));
      }
    }
    return new PipelineRunner(
        steps,
        runs,
        projects,
        configs,
        specSources,
        provider(),
        transactions,
        cancellation,
        runId -> log,
        InstantSource.system(),
        new WorkDir(Path.of(System.getProperty("java.io.tmpdir"), "emitkit-wrk03")),
        mock(StepTimings.class),
        new RunEvents(mock(DomainEventPublisher.class), projects));
  }

  /** A COMMIT_OUTPUT that records the FETCH_SPEC output it sees, then continues. */
  private PipelineStep commitRecordingFetch() {
    return new PipelineStep() {
      @Override
      public StepName name() {
        return COMMIT_OUTPUT;
      }

      @Override
      public StepResult execute(RunContext ctx) {
        fetchSeenByCommit = ctx.output(FETCH_SPEC, FetchOutput.class).orElseThrow();
        return new StepResult.Continue(COMMIT_OUTPUT.name() + "-out");
      }
    };
  }

  private static PipelineStep noOp(StepName name) {
    return new PipelineStep() {
      @Override
      public StepName name() {
        return name;
      }

      @Override
      public StepResult execute(RunContext ctx) {
        return new StepResult.Continue(name.name() + "-out");
      }
    };
  }

  /** Hands the test's in-memory VCS to the runner, whatever the creator. */
  private VcsProvider provider() {
    return new VcsProvider() {
      @Override
      public VcsProviderId id() {
        return VcsProviderId.GITHUB;
      }

      @Override
      public VcsClient forUser(String accessToken) {
        throw new UnsupportedOperationException("forUser");
      }

      @Override
      public VcsClient forProject(String creatorUserId) {
        return projectClient;
      }

      @Override
      public VcsClient forUser(String accessToken, String userId, RateLimitPolicy policy) {
        throw new UnsupportedOperationException("forUser");
      }

      @Override
      public VcsClient forProject(String creatorUserId, RateLimitPolicy policy) {
        throw new UnsupportedOperationException("forProject with policy");
      }

      @Override
      public WebhookVerifier webhookVerifier() {
        throw new UnsupportedOperationException("webhookVerifier");
      }
    };
  }

  private void assertFailed(GenerationRun run, String code, String message) {
    assertThat(run.getStatus()).isEqualTo(RunStatus.FAILED);
    assertThat(run.getFailureCode()).isEqualTo(code);
    assertThat(run.getFailureMessage()).isEqualTo(message);
  }

  private GenerationRun reload() {
    return reload(runId);
  }

  private GenerationRun reload(String id) {
    return runs.findById(id).orElseThrow();
  }

  /**
   * The snapshot repository with a barrier on each insert. The barrier waits for the other run's
   * lookup first. Counts the inserts, and unwraps reflective calls so the step sees the real
   * exception.
   */
  private SpecSnapshotRepository racingSnapshots(
      CyclicBarrier bothLookedUp, AtomicInteger inserts) {
    return (SpecSnapshotRepository)
        Proxy.newProxyInstance(
            getClass().getClassLoader(),
            new Class<?>[] {SpecSnapshotRepository.class},
            (proxy, method, args) -> {
              if (method.getName().equals("save") || method.getName().equals("saveAndFlush")) {
                inserts.incrementAndGet();
                bothLookedUp.await(30, TimeUnit.SECONDS);
              }
              try {
                return method.invoke(snapshots, args);
              } catch (InvocationTargetException e) {
                throw e.getCause();
              }
            });
  }

  /** A document with {@code count} operations, each referring to a schema that does not exist. */
  private static String unresolvedRefs(int count) {
    StringBuilder yaml =
        new StringBuilder("openapi: 3.0.3\ninfo:\n  title: Pets\n  version: 1.0.0\npaths:\n");
    for (int i = 0; i < count; i++) {
      yaml.append("  /p")
          .append(i)
          .append(":\n    get:\n      responses:\n        '200':\n          description: ok\n")
          .append("          content:\n            application/json:\n              schema:\n")
          .append("                $ref: '#/components/schemas/Missing")
          .append(i)
          .append("'\n");
    }
    return yaml.toString();
  }

  /** Boots JPA and Flyway against the container, with the domain's entities and repositories. */
  @SpringBootConfiguration
  @EnableAutoConfiguration
  @EntityScan("dev.emitkit.domain")
  @EnableJpaRepositories("dev.emitkit.domain")
  static class TestApp {}
}
