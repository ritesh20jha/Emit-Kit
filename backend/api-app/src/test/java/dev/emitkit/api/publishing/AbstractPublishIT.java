package dev.emitkit.api.publishing;

import static dev.emitkit.common.flags.FeatureFlag.DIRECT_PUBLISH;
import static dev.emitkit.domain.Role.ADMIN;
import static dev.emitkit.domain.Role.EDITOR;
import static dev.emitkit.domain.Role.VIEWER;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RabbitTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.api.flags.FlagTestSupport;
import dev.emitkit.api.flags.FlagTestSupport.FlagSwitch;
import dev.emitkit.api.tokens.TokenGenerator;
import dev.emitkit.common.messaging.PublishJob;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.domain.ApiToken;
import dev.emitkit.domain.ApiTokenRepository;
import dev.emitkit.domain.ChangeType;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.GenerationRunRepository;
import dev.emitkit.domain.OrgMember;
import dev.emitkit.domain.OrgMemberRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.OutboxEventRepository;
import dev.emitkit.domain.OutputKind;
import dev.emitkit.domain.OutputMode;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectConfig;
import dev.emitkit.domain.ProjectConfigRepository;
import dev.emitkit.domain.ProjectPublishTarget;
import dev.emitkit.domain.ProjectPublishTargetRepository;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.PublishCredential;
import dev.emitkit.domain.PublishCredentialRepository;
import dev.emitkit.domain.PublishGenerator;
import dev.emitkit.domain.PublishJobRecord;
import dev.emitkit.domain.PublishJobRecordRepository;
import dev.emitkit.domain.PublishMode;
import dev.emitkit.domain.PublishRegistry;
import dev.emitkit.domain.RoleSource;
import dev.emitkit.domain.RunTrigger;
import dev.emitkit.domain.SdkVersion;
import dev.emitkit.domain.SdkVersionRepository;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceKind;
import dev.emitkit.domain.SpecSourceRepository;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import dev.emitkit.domain.VersionStrategy;
import dev.emitkit.domain.storage.ArtifactStorage;
import dev.emitkit.domain.storage.NoSuchArtifactException;
import dev.emitkit.vcs.VcsProvider;
import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The setup shared by the publishing integration tests. Both subclasses inherit the same Spring
 * configuration, so they run on one cached application context. Every test works on fresh rows, so
 * rows and messages are told apart by their own ids.
 */
@SpringBootTest(
    properties = {
      "emitkit.vault.cipher=local",
      GitHubTestCredentials.CLIENT_ID,
      GitHubTestCredentials.CLIENT_SECRET
    })
@AutoConfigureMockMvc
@Import({
  RedisTestConfig.class,
  PostgresTestConfig.class,
  RabbitTestConfig.class,
  FlagTestSupport.class,
  AbstractPublishIT.TestSupport.class
})
abstract class AbstractPublishIT {

  protected static final JsonMapper JSON = JsonMapper.builder().build();
  protected static final String SPEC_PATH = "openapi.yaml";

  /** Upper bound on every wait in the concurrency tests. Reaching it fails the test. */
  protected static final long WAIT_SECONDS = 15;

  /**
   * Boot 4 does not wire Spring Security's MockMvc support, so the security chain needs this. The
   * artifact store replaces the S3 one, so tests can seed logs and count open streams.
   */
  @TestConfiguration(proxyBeanMethods = false)
  static class TestSupport {
    @Bean
    MockMvcBuilderCustomizer securityMockMvc() {
      return builder -> builder.apply(springSecurity());
    }

    @Bean
    @Primary
    MemoryArtifacts memoryArtifacts() {
      return new MemoryArtifacts();
    }
  }

  /** Keeps stored objects in memory, and counts the streams that were opened and not closed. */
  static class MemoryArtifacts implements ArtifactStorage {

    final Map<String, byte[]> objects = new ConcurrentHashMap<>();
    final AtomicInteger openStreams = new AtomicInteger();

    @Override
    public void put(String key, Path file) {
      throw new UnsupportedOperationException("tests store bytes through objects");
    }

    @Override
    public InputStream get(String key) {
      byte[] bytes = objects.get(key);
      if (bytes == null) {
        throw new NoSuchArtifactException(key, null);
      }
      return new CountedStream(bytes);
    }

    @Override
    public void delete(String key) {
      objects.remove(key);
    }

    @Override
    public List<String> listOlderThan(String prefix, Instant cutoff) {
      return List.of();
    }

    /** A stream that counts itself as open until it is closed, once. */
    private final class CountedStream extends FilterInputStream {

      private final AtomicBoolean closed = new AtomicBoolean();

      CountedStream(byte[] bytes) {
        super(new ByteArrayInputStream(bytes));
        openStreams.incrementAndGet();
      }

      @Override
      public void close() throws IOException {
        if (closed.compareAndSet(false, true)) {
          openStreams.decrementAndGet();
          super.close();
        }
      }
    }
  }

  /** One organization with an admin, an editor and a viewer. */
  protected record Fixture(Organization org, User admin, User editor, User viewer) {}

  @MockitoBean protected VcsProvider vcsProvider;
  @MockitoSpyBean protected RabbitTemplate rabbit;

  @Autowired protected MockMvc mvc;
  @Autowired protected JdbcTemplate jdbc;
  @Autowired protected FlagSwitch flags;
  @Autowired protected AmqpAdmin amqp;
  @Autowired protected MemoryArtifacts storage;
  @Autowired protected UserRepository users;
  @Autowired protected OrganizationRepository organizations;
  @Autowired protected OrgMemberRepository orgMembers;
  @Autowired protected ProjectRepository projects;
  @Autowired protected ProjectConfigRepository configs;
  @Autowired protected GenerationRunRepository runs;
  @Autowired protected SpecSourceRepository sources;
  @Autowired protected SdkVersionRepository sdkVersions;
  @Autowired protected PublishCredentialRepository credentials;
  @Autowired protected ProjectPublishTargetRepository targets;
  @Autowired protected PublishJobRecordRepository jobs;
  @Autowired protected ApiTokenRepository tokens;
  @Autowired protected OutboxEventRepository outbox;

  @BeforeEach
  void resetSharedState() {
    flags.resetAll();
    flags.set(DIRECT_PUBLISH, true);
    amqp.purgeQueue(Queues.PUBLISH_QUEUE, false);
  }

  /** A fresh organization with an admin, an editor and a viewer. */
  protected Fixture newOrg() {
    String slug = UUID.randomUUID().toString();
    Organization org =
        organizations.save(new Organization(null, null, slug, slug, slug, false, null));
    User admin = newUser();
    User editor = newUser();
    User viewer = newUser();
    orgMembers.save(new OrgMember(org.getId(), admin.getId(), ADMIN, RoleSource.SYNC));
    orgMembers.save(new OrgMember(org.getId(), editor.getId(), EDITOR, RoleSource.SYNC));
    orgMembers.save(new OrgMember(org.getId(), viewer.getId(), VIEWER, RoleSource.SYNC));
    return new Fixture(org, admin, editor, viewer);
  }

  protected User newUser() {
    long githubId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
    String login = "user-" + UUID.randomUUID();
    return users.save(
        new User(null, githubId, login, null, null, "https://avatars.example.com/" + login));
  }

  /**
   * A project of the fixture's org, with a SPEC_VERSION config. Its default source comes with it.
   */
  protected Project newProject(Fixture f, String repo) {
    Project project =
        projects.save(
            new Project(
                null,
                f.org().getId(),
                repo,
                SPEC_PATH,
                "main",
                OutputMode.APPEND,
                f.admin().getId()));
    ProjectConfig config =
        new ProjectConfig(
            null, project.getId(), 1, VersionStrategy.SPEC_VERSION, f.admin().getId());
    config.setOutputs(List.of(OutputKind.SDK));
    configs.save(config);
    return project;
  }

  protected String defaultSourceId(Project project) {
    return sources.findDefault(project.getId()).orElseThrow().getId();
  }

  /** A REPO_FILE source at {@code specs/billing.yaml}, next to the default source. */
  protected SpecSource billingSource(Project project) {
    return sources.save(
        new SpecSource(
            null,
            project.getId(),
            "billing-api",
            "billing-api",
            SpecSourceKind.REPO_FILE,
            "specs/billing.yaml",
            null));
  }

  /** A publish credential of the project's organization, for the registry of {@code registry}. */
  protected PublishCredential credential(Project project, PublishRegistry registry) {
    return credentials.save(
        new PublishCredential(
            null,
            project.getOrgId(),
            registry,
            "cred-" + UUID.randomUUID(),
            "ciphertext-not-read-here",
            "{}",
            project.getCreatedBy()));
  }

  /** A target of the project, enabled or not as told, with a credential for its registry. */
  protected ProjectPublishTarget target(
      Project project,
      String sourceId,
      PublishGenerator generator,
      PublishMode mode,
      boolean enabled) {
    String credentialId = credential(project, generator.registry()).getId();
    ProjectPublishTarget target =
        new ProjectPublishTarget(null, project.getId(), sourceId, generator, credentialId, mode);
    target.setEnabled(enabled);
    return targets.saveAndFlush(target);
  }

  /** A committed run of the project on the spec source {@code sourceId}. */
  protected GenerationRun newRun(Project project, String sourceId, RunTrigger trigger) {
    ProjectConfig config = configs.findLatest(project.getId()).orElseThrow();
    GenerationRun run =
        new GenerationRun(null, project.getId(), config.getId(), trigger, false, null);
    run.setSpecSourceId(sourceId);
    return runs.saveAndFlush(run);
  }

  /** A released version of the run, as the worker records it. */
  protected SdkVersion newVersion(GenerationRun run, String version) {
    return sdkVersions.saveAndFlush(
        new SdkVersion(null, run.getProjectId(), version, run.getId(), ChangeType.MINOR, "", null));
  }

  /** A queued job of the run and target, written directly so a test controls its state. */
  protected PublishJobRecord newJob(GenerationRun run, ProjectPublishTarget target) {
    return jobs.saveAndFlush(new PublishJobRecord(null, run.getId(), target.getId()));
  }

  protected List<PublishJobRecord> jobsOf(GenerationRun run) {
    return jobs.findByRunId(run.getId());
  }

  /**
   * A bearer header for a new API token of the org, with the scopes given. The token is stored the
   * way the token service stores it, so the bearer filter accepts it.
   */
  protected String apiToken(Organization org, User owner, String... scopes) {
    TokenGenerator.GeneratedToken generated = TokenGenerator.generate();
    tokens.save(
        new ApiToken(
            null,
            org.getId(),
            "ci",
            generated.hash(),
            generated.prefix(),
            List.of(scopes),
            owner.getId(),
            Instant.now(),
            null));
    return "Bearer " + generated.plaintext();
  }

  /** The request post-processor that signs the request in as {@code user}. */
  protected static RequestPostProcessor signedInAs(User user) {
    return authentication(
        new OAuth2AuthenticationToken(
            new EmitKitUser(user.getId(), user.getLogin()), List.of(), "github"));
  }

  protected JsonNode json(String body) {
    return JSON.readTree(body);
  }

  /**
   * Whether the job's row is committed, as another connection sees it. The count runs on a new
   * thread: on the request thread, JDBC would reuse the open transaction of the publish, which has
   * not committed yet, and see its own uncommitted row.
   */
  protected boolean jobRowCommitted(String jobId) {
    Integer count =
        CompletableFuture.supplyAsync(() ->
                jdbc.queryForObject(
                    "select count(*) from publish_jobs where id = ?", Integer.class, jobId))
            .join();
    return count != null && count == 1;
  }

  /**
   * Asserts that exactly {@code jobIds} were sent to the publish exchange, each once. Messages of
   * other tests are not counted: the spy sees only this test's sends.
   */
  protected void assertSent(String... jobIds) {
    verify(rabbit, times(jobIds.length))
        .convertAndSend(
            eq(Queues.PUBLISH_EXCHANGE), eq(Queues.PUBLISH_ROUTING_KEY), any(PublishJob.class));
    for (String jobId : jobIds) {
      verify(rabbit, times(1))
          .convertAndSend(
              eq(Queues.PUBLISH_EXCHANGE),
              eq(Queues.PUBLISH_ROUTING_KEY),
              eq(new PublishJob(jobId, 1)));
    }
  }

  /** Drains the publish queue and returns the ids in {@code own} that were waiting on it. */
  protected List<String> queuedJobIdsOf(Collection<String> own) {
    List<String> ids = new ArrayList<>();
    while (rabbit.receiveAndConvert(Queues.PUBLISH_QUEUE, 1000) instanceof PublishJob job) {
      if (own.contains(job.jobId())) {
        ids.add(job.jobId());
      }
    }
    return ids;
  }

  /** The PublishFinished event data for one job, as committed to the outbox. */
  protected List<JsonNode> publishFinishedFor(String jobId) {
    return outbox.findAll().stream()
        .filter(row -> "PublishFinished".equals(row.getType()))
        .map(row -> JSON.readTree(row.getPayload()).get("data"))
        .filter(data -> jobId.equals(data.get("publishJobId").asString()))
        .toList();
  }

  /** Waits for a latch with a bound. A timeout fails the test instead of hanging it. */
  protected static void await(CountDownLatch latch) {
    try {
      if (!latch.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
        throw new IllegalStateException("latch not released within " + WAIT_SECONDS + "s");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  protected static void shutdown(ExecutorService pool) {
    pool.shutdownNow();
    try {
      pool.awaitTermination(WAIT_SECONDS, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
