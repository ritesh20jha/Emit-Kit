package dev.emitkit.worker.publish;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.error.TransientException;
import dev.emitkit.common.messaging.PublishJob;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.common.publish.PublishSecrets;
import dev.emitkit.common.secret.SecretCipher;
import dev.emitkit.common.secret.SecretContext;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.GenerationRunRepository;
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
import dev.emitkit.domain.PublishJobFinisher;
import dev.emitkit.domain.PublishJobRecord;
import dev.emitkit.domain.PublishJobRecordRepository;
import dev.emitkit.domain.PublishJobStatus;
import dev.emitkit.domain.PublishRegistry;
import dev.emitkit.domain.SdkVersion;
import dev.emitkit.domain.SdkVersionRepository;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceKind;
import dev.emitkit.domain.SpecSourceRepository;
import dev.emitkit.domain.storage.ArtifactStorage;
import dev.emitkit.domain.storage.StorageException;
import dev.emitkit.vcs.CommitFile;
import dev.emitkit.vcs.VcsClient;
import dev.emitkit.vcs.VcsProvider;
import dev.emitkit.vcs.error.VcsAuthException;
import dev.emitkit.vcs.fake.InMemoryVcsClient;
import dev.emitkit.worker.sandbox.CancellationToken;
import dev.emitkit.worker.sandbox.PublishSandboxRequest;
import dev.emitkit.worker.sandbox.PublishSandboxResult;
import dev.emitkit.worker.sandbox.PublishSandboxRunner;
import dev.emitkit.worker.sandbox.SandboxInfraException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.stubbing.Answer;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class PublishJobRunnerTest {

  private static final String ORG = "org1";
  private static final String PROJECT = "proj1";
  private static final String RUN = "run1";
  private static final String TARGET = "tgt1";
  private static final String CREDENTIAL = "cred1";
  private static final String JOB = "job1";
  private static final String TOKEN = "npm_T0K3N_UNIQUE_9f2c1e";
  private static final String CIPHERTEXT = "cipher-text";
  private static final String REPO = "acme/api";
  private static final String OUT_REPO = "acme/out";
  private static final String DIR = ".emitkit/sdk/typescript/";
  private static final String TAG = "sdk/v1.2.3";
  private static final String VERSION = "1.2.3";
  private static final String LOG_KEY = "publish-logs/org1/job1.log";
  private static final String PACKAGE_JSON =
      "{\"name\":\"emitkit-it\",\"version\":\"1.2.3\",\"files\":[\"dist\"]}";
  private static final String SUCCESS = "+ emitkit-it@1.2.3\n";

  private final PublishJobRecordRepository jobs = mock(PublishJobRecordRepository.class);
  private final ProjectPublishTargetRepository targets = mock(ProjectPublishTargetRepository.class);
  private final PublishCredentialRepository credentials = mock(PublishCredentialRepository.class);
  private final ProjectRepository projects = mock(ProjectRepository.class);
  private final GenerationRunRepository runs = mock(GenerationRunRepository.class);
  private final ProjectConfigRepository configs = mock(ProjectConfigRepository.class);
  private final SdkVersionRepository releases = mock(SdkVersionRepository.class);
  private final SpecSourceRepository sources = mock(SpecSourceRepository.class);
  private final SecretCipher cipher = mock(SecretCipher.class);
  private final VcsProvider vcsProvider = mock(VcsProvider.class);
  private final PublishSandboxRunner sandbox = mock(PublishSandboxRunner.class);
  private final InMemoryVcsClient vcs = new InMemoryVcsClient();
  private final RecordingTransactions transactions = new RecordingTransactions();
  private final FakeStorage storage = new FakeStorage(this::noTransactionDuring);
  private final List<Sent> sent = new ArrayList<>();

  /** Calls made while a transaction was open. Must stay empty. */
  private final List<String> transactionsDuringIo = new ArrayList<>();

  private final PublishJobRecord job = new PublishJobRecord(JOB, RUN, TARGET);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private final Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
  private Level savedLevel;

  private PublishJobPlanner planner;
  private PublishJobFinisher finisher;
  private PublishJobRunner runner;
  private SpecSource source;
  private Project project;
  private GenerationRun run;
  private int commitsAtSandbox = -1;

  /** One request the fake sandbox received, read while its input files still exist. */
  private record Sent(
      PublishJobStatus jobStatus,
      List<Entry> input,
      List<Entry> credentials,
      PublishSandboxRequest request) {}

  private record Entry(String name, int mode, byte[] content) {}

  /** Marks a transaction as active the way the real manager does, and counts commits. */
  private static final class RecordingTransactions implements PlatformTransactionManager {

    int commits;

    @Override
    public TransactionStatus getTransaction(TransactionDefinition definition) {
      TransactionSynchronizationManager.setActualTransactionActive(true);
      return new SimpleTransactionStatus();
    }

    @Override
    public void commit(TransactionStatus status) {
      TransactionSynchronizationManager.setActualTransactionActive(false);
      commits++;
    }

    @Override
    public void rollback(TransactionStatus status) {
      TransactionSynchronizationManager.setActualTransactionActive(false);
    }
  }

  private static final class FakeStorage implements ArtifactStorage {

    final Map<String, byte[]> objects = new LinkedHashMap<>();
    private final java.util.function.Consumer<String> guard;
    private RuntimeException failure;

    FakeStorage(java.util.function.Consumer<String> guard) {
      this.guard = guard;
    }

    void failWith(RuntimeException error) {
      failure = error;
    }

    @Override
    public void put(String key, Path file) {
      guard.accept("storage:put");
      if (failure != null) {
        throw failure;
      }
      try {
        objects.put(key, Files.readAllBytes(file));
      } catch (IOException e) {
        throw new java.io.UncheckedIOException(e);
      }
    }

    @Override
    public InputStream get(String key) {
      throw new UnsupportedOperationException("get");
    }

    @Override
    public void delete(String key) {
      throw new UnsupportedOperationException("delete");
    }

    @Override
    public List<String> listOlderThan(String prefix, java.time.Instant cutoff) {
      throw new UnsupportedOperationException("listOlderThan");
    }
  }

  @BeforeEach
  void setUp() {
    savedLevel = root.getLevel();
    root.setLevel(Level.TRACE);
    logs.start();
    root.addAppender(logs);
    var registry =
        new PublishRegistryProperties(
            new PublishRegistryProperties.Npm("https://registry.npmjs.org"),
            new PublishRegistryProperties.Pypi(
                "https://upload.pypi.org/legacy/", "https://pypi.org/project/"),
            new PublishRegistryProperties.MavenCentral(
                "https://central.sonatype.com", "https://repo1.maven.org/maven2"));
    planner = plannerWith(List.of(new NpmPublisher(registry)));
    finisher = spy(new PublishJobFinisher(jobs));
    runner = runnerFor(planner);

    when(jobs.findByIdForUpdate(JOB)).thenReturn(Optional.of(job));
    when(targets.findById(TARGET))
        .thenReturn(
            Optional.of(
                new ProjectPublishTarget(
                    TARGET, PROJECT, "src1", PublishGenerator.TYPESCRIPT, CREDENTIAL, "ON_MERGE")));
    when(credentials.findById(CREDENTIAL))
        .thenReturn(
            Optional.of(
                new PublishCredential(
                    CREDENTIAL, ORG, PublishRegistry.NPM, "npm", CIPHERTEXT, "{}", "user1")));
    project = mock(Project.class);
    when(project.getOrgId()).thenReturn(ORG);
    when(project.getRepoFullName()).thenReturn(REPO);
    when(project.getCreatedBy()).thenReturn("user1");
    when(projects.findById(PROJECT)).thenReturn(Optional.of(project));
    run = mock(GenerationRun.class);
    when(run.getProjectId()).thenReturn(PROJECT);
    when(run.getConfigId()).thenReturn("cfg1");
    when(run.getSpecSourceId()).thenReturn("src1");
    when(runs.findById(RUN)).thenReturn(Optional.of(run));
    ProjectConfig config = mock(ProjectConfig.class);
    when(config.getOutputDir()).thenReturn(".emitkit/");
    when(configs.findById("cfg1")).thenReturn(Optional.of(config));
    stubRelease(VERSION);
    source =
        new SpecSource(
            null, PROJECT, "Default", "default", SpecSourceKind.REPO_FILE, "openapi.yaml", null);
    when(sources.findById("src1")).thenReturn(Optional.of(source));
    when(cipher.decrypt(eq(CIPHERTEXT), any(SecretContext.class)))
        .thenReturn(new PublishSecrets(TOKEN, null, null).toJson());
    VcsClient guarded = guardedVcs();
    when(vcsProvider.forProject("user1")).thenReturn(guarded);
    when(sandbox.run(any(PublishSandboxRequest.class), any(CancellationToken.class)))
        .thenAnswer(this::sandboxRuns);

    vcs.createRepo("acme", "api", false);
    seed(REPO, TAG, Map.of(DIR + "package.json", PACKAGE_JSON));
  }

  @AfterEach
  void tearDown() {
    root.detachAppender(logs);
    logs.stop();
    root.setLevel(savedLevel);
  }

  @Test
  void queuedJob_runsOnce_setsRunningThenSucceeded() {
    runner.run(JOB, 1, false);

    assertThat(sent).hasSize(1);
    assertThat(sent.getFirst().jobStatus()).isEqualTo(PublishJobStatus.RUNNING);
    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.SUCCEEDED);
    assertThat(job.getRegistryUrl()).isEqualTo("https://registry.npmjs.org/emitkit-it/1.2.3");
    assertThat(job.getLogRef()).isEqualTo(LOG_KEY);
    assertThat(job.getFinishedAt()).isNotNull();
  }

  @Test
  void freshDuplicateDelivery_ofRunningJob_isDropped() {
    job.markRunning();

    runner.run(JOB, 1, false);

    assertThat(sent).isEmpty();
    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.RUNNING);
  }

  @Test
  void redeliveredRunningJob_runsAgain() {
    job.markRunning();

    runner.run(JOB, 1, true);
    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.SUCCEEDED);

    job.markRunning();
    runner.run(JOB, 2, false);
    assertThat(sent).hasSize(2);
  }

  @Test
  void terminalJob_isDropped() {
    job.markRunning();
    job.finish(PublishJobStatus.SUCCEEDED, "https://x/y/1", LOG_KEY, Instant.now());

    runner.run(JOB, 2, true);

    assertThat(sent).isEmpty();
    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.SUCCEEDED);
  }

  @Test
  void unknownJob_acksAndLogsWarning() {
    runner.run("missing", 1, false);

    assertThat(sent).isEmpty();
    assertThat(warnings()).anyMatch(m -> m.contains("missing"));
  }

  @Test
  void credentialOfAnotherOrg_failsPermanently() {
    when(credentials.findById(CREDENTIAL))
        .thenReturn(
            Optional.of(
                new PublishCredential(
                    CREDENTIAL, "other-org", PublishRegistry.NPM, "n", CIPHERTEXT, "{}", "u")));

    runner.run(JOB, 1, false);

    assertFailed("credential belongs to another org");
  }

  @Test
  void tagMissing_failsJobWithMergeFirstMessage() {
    stubRelease("9.9.9");

    runner.run(JOB, 1, false);

    assertFailed("tag sdk/v9.9.9 not found; merge the pull request first");
  }

  @Test
  void packageVersionMismatch_failsJob() {
    seed(REPO, "sdk/v1.2.4", Map.of(DIR + "package.json", PACKAGE_JSON.replace("1.2.3", "2.0.0")));
    stubRelease("1.2.4");

    runner.run(JOB, 1, false);

    assertFailed("package.json version 2.0.0 does not match release 1.2.4");
  }

  @Test
  void emptyPackage_failsJobPermanently() {
    vcs.createRepo("acme", "empty", false);
    when(project.getRepoFullName()).thenReturn("acme/empty");
    seed("acme/empty", "sdk/v1.2.5", Map.of("README.md", "hello"));
    stubRelease("1.2.5");

    runner.run(JOB, 1, false);

    assertFailed("no package at " + DIR + " in sdk/v1.2.5");
  }

  @Test
  void fetchesFilesAtTheTag_notTheDefaultBranch() {
    vcs.commitTree(
        REPO,
        "main",
        List.of(
            new CommitFile(DIR + "package.json", PACKAGE_JSON.replace("1.2.3", "9.9.9")),
            new CommitFile(DIR + "main-only.ts", "export const leak = 1;")),
        "main moved on");

    runner.run(JOB, 1, false);

    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.SUCCEEDED);
    List<Entry> input = sent.getFirst().input();
    assertThat(input.stream().map(Entry::name).toList()).containsExactly("package.json");
    assertThat(contentOf(input, "package.json")).isEqualTo(PACKAGE_JSON);
  }

  @Test
  void usesSourceTagPrefixAndLayout() {
    SpecSource billing =
        new SpecSource(
            null, PROJECT, "Billing", "billing", SpecSourceKind.REPO_FILE, "x.yaml", null);
    when(sources.findById("src1")).thenReturn(Optional.of(billing));
    seed(
        REPO,
        "billing/sdk/v1.2.3",
        Map.of(
            ".emitkit/billing/sdk/typescript/package.json",
            PACKAGE_JSON.replace("\"files\"", "\"description\":\"billing\",\"files\"")));

    runner.run(JOB, 1, false);

    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.SUCCEEDED);
    assertThat(contentOf(sent.getFirst().input(), "package.json"))
        .contains("\"description\":\"billing\"");
  }

  @Test
  void separateOutputMode_readsTheTagInTheOutputRepo() {
    vcs.createRepo("acme", "out", false);
    seed(
        OUT_REPO,
        "sdk/v1.2.6",
        Map.of(DIR + "package.json", PACKAGE_JSON.replace("1.2.3", "1.2.6")));
    when(project.getOutputMode()).thenReturn(OutputMode.SEPARATE);
    when(project.getOutputRepoFullName()).thenReturn(OUT_REPO);
    stubRelease("1.2.6");

    runner.run(JOB, 1, false);

    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.SUCCEEDED);
    assertThat(sent.getFirst().input().getFirst().name()).isEqualTo("package.json");
  }

  @Test
  void nullSpecSource_usesProjectDefaultSource() {
    when(run.getSpecSourceId()).thenReturn(null);
    when(sources.findDefault(PROJECT)).thenReturn(Optional.of(source));

    runner.run(JOB, 1, false);

    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.SUCCEEDED);
    verify(sources).findDefault(PROJECT);
  }

  @Test
  void runWithoutReleasedVersion_failsPermanently() {
    when(releases.findFirstByRunId(RUN)).thenReturn(Optional.empty());

    runner.run(JOB, 1, false);

    assertFailed("run has no released version");
  }

  @Test
  void targetOfAnotherProject_failsPermanently() {
    when(run.getProjectId()).thenReturn("other-proj");

    runner.run(JOB, 1, false);

    assertFailed("target belongs to another project");
  }

  @Test
  void credentialRegistryMismatch_failsPermanently() {
    when(credentials.findById(CREDENTIAL))
        .thenReturn(
            Optional.of(
                new PublishCredential(
                    CREDENTIAL, ORG, PublishRegistry.PYPI, "p", CIPHERTEXT, "{}", "u")));

    runner.run(JOB, 1, false);

    assertFailed("credential registry does not match the target");
  }

  @Test
  void noPublisherForRegistry_failsWithMessage() {
    PublishJobRunner bare = runnerFor(plannerWith(List.of()));

    bare.run(JOB, 1, false);

    assertFailed("no publisher for NPM");
    assertThat(sent).isEmpty();
  }

  @Test
  void permanentFailure_finishesFailedWithoutRetry() {
    stubRelease("9.9.9");

    runner.run(JOB, 1, false);

    verify(sandbox, never()).run(any(), any());
    verify(finisher).finish(JOB, PublishJobStatus.FAILED, null, LOG_KEY, "PUBLISH_FAILED");
  }

  @Test
  void vcsAuthFailure_finishesFailed_withClassOnlyNote() {
    vcs.failNext("listBlobShas", new VcsAuthException("token for user expired"));

    runner.run(JOB, 1, false);

    assertFailed("publish failed before the sandbox ran: VcsAuthException");
    assertThat(storedLog()).doesNotContain("expired");
  }

  @Test
  void vcsTransientFailure_rethrownWithoutCause() {
    vcs.failNext(
        "listBlobShas",
        new TransientException(
            ErrorCode.VCS_RATE_LIMITED, "rate", Map.of(), new RuntimeException("inner")));

    TransientException thrown =
        catchThrowableOfType(() -> runner.run(JOB, 1, false), TransientException.class);

    assertThat(thrown).isNotNull();
    assertThat(thrown.getCause()).isNull();
    assertThat(thrown.getMessage()).contains(JOB);
    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.RUNNING);
  }

  @Test
  void sandboxInfraError_routedToRetryQueue_withNextAttempt() {
    when(sandbox.run(any(), any()))
        .thenThrow(new SandboxInfraException("docker is down", new IOException("socket")));
    var rabbit = mock(RabbitTemplate.class);
    var router =
        new PublishRetryRouter(jobs, planner, new PublishLogStore(storage), finisher, rabbit);

    TransientException failure =
        catchThrowableOfType(() -> runner.run(JOB, 1, false), TransientException.class);
    router.route(new PublishJob(JOB, 1), failure);

    verify(rabbit).convertAndSend("", Queues.PUBLISH_RETRY_QUEUE, new PublishJob(JOB, 2));
    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.RUNNING);
  }

  @Test
  void retriesExhausted_finishesFailed_andSendsToDlq() {
    when(sandbox.run(any(), any())).thenThrow(new SandboxInfraException("docker is down", null));
    var rabbit = mock(RabbitTemplate.class);
    var router =
        new PublishRetryRouter(jobs, planner, new PublishLogStore(storage), finisher, rabbit);

    TransientException failure =
        catchThrowableOfType(() -> runner.run(JOB, 1, false), TransientException.class);
    router.route(new PublishJob(JOB, Queues.MAX_ATTEMPTS), failure);

    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.FAILED);
    verify(rabbit).convertAndSend("", Queues.PUBLISH_DLQ, new PublishJob(JOB, Queues.MAX_ATTEMPTS));
  }

  @Test
  void sandboxTimeout_finishesFailed() {
    when(sandbox.run(any(), any())).thenReturn(new PublishSandboxResult(-1, "partial", true));

    runner.run(JOB, 1, false);

    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.FAILED);
    verify(finisher).finish(JOB, PublishJobStatus.FAILED, null, LOG_KEY, "SANDBOX_TIMEOUT");
    assertThat(storedLog()).isEqualTo("partial");
  }

  @Test
  void nonZeroExit_finishesFailed_noRetry() {
    when(sandbox.run(any(), any()))
        .thenReturn(new PublishSandboxResult(1, "npm error code E401\n", false));

    runner.run(JOB, 1, false);

    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.FAILED);
    verify(finisher).finish(JOB, PublishJobStatus.FAILED, null, LOG_KEY, "PUBLISH_FAILED");
  }

  @Test
  void logArtifact_writtenUnderPublishLogsKey_onSuccessAndFailure() {
    runner.run(JOB, 1, false);
    assertThat(storedLog()).isEqualTo(SUCCESS);

    var second = new PublishJobRecord("job2", RUN, TARGET);
    when(jobs.findByIdForUpdate("job2")).thenReturn(Optional.of(second));
    when(sandbox.run(any(), any()))
        .thenReturn(new PublishSandboxResult(1, "npm error code E401\n", false));

    runner.run("job2", 1, false);

    assertThat(second.getStatus()).isEqualTo(PublishJobStatus.FAILED);
    assertThat(second.getLogRef()).isEqualTo("publish-logs/org1/job2.log");
    assertThat(storage.objects.get("publish-logs/org1/job2.log"))
        .isEqualTo("npm error code E401\n".getBytes(StandardCharsets.UTF_8));
  }

  @Test
  void credentialsTarGoesOnlyToTheSandboxRequest() {
    runner.run(JOB, 1, false);

    Entry npmrc = sent.getFirst().credentials().getFirst();
    assertThat(npmrc.name()).isEqualTo(".npmrc");
    assertThat(npmrc.mode() & 0777).isEqualTo(0600);
    assertThat(new String(npmrc.content(), StandardCharsets.UTF_8)).contains(TOKEN);
    assertThat(storage.objects.values()).noneMatch(bytes -> contains(bytes, TOKEN));
    assertThat(job.getRegistryUrl()).doesNotContain(TOKEN);
    assertThat(job.getLogRef()).doesNotContain(TOKEN);
    SecretLogs.assertNoSecret(logs.list, TOKEN);
  }

  @Test
  void containerlessFailure_afterCredentialsDecrypted_stillStoresNoSecret() {
    when(sandbox.run(any(), any()))
        .thenThrow(new IllegalStateException("create failed with " + TOKEN));

    TransientException thrown =
        catchThrowableOfType(() -> runner.run(JOB, 1, false), TransientException.class);

    assertThat(thrown).isNotNull();
    assertThat(thrown.getCause()).isNull();
    assertThat(thrown.getMessage()).doesNotContain(TOKEN);
    assertThat(storage.objects).isEmpty();
    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.RUNNING);
    SecretLogs.assertNoSecret(logs.list, TOKEN);
  }

  @Test
  void storageFailureOnLogUpload_isTransient_andJobStaysRunning() {
    storage.failWith(new StorageException("storage down", null));

    TransientException thrown =
        catchThrowableOfType(() -> runner.run(JOB, 1, false), TransientException.class);

    assertThat(thrown).isNotNull();
    assertThat(thrown.getCause()).isNull();
    assertThat(thrown.getMessage())
        .isEqualTo("publish job job1 failed transiently (StorageException)");
    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.RUNNING);
  }

  @Test
  void rawStorageFailureInNotePath_ofPermanentFailure_becomesBoundedTransient() {
    stubRelease("9.9.9");
    storage.failWith(new IllegalStateException("s3 403 AccessDenied for bucket"));

    TransientException thrown =
        catchThrowableOfType(() -> runner.run(JOB, 1, false), TransientException.class);

    assertThat(thrown).isNotNull();
    assertThat(thrown.getCause()).isNull();
    assertThat(thrown.getMessage()).doesNotContain("AccessDenied");
    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.RUNNING);
    verify(finisher, never()).finish(any(), any(), any(), any(), any());
  }

  @Test
  void cancellationInNotePath_ofPermanentFailure_propagates() {
    stubRelease("9.9.9");
    var cancelled = new CancellationException("shutdown");
    storage.failWith(cancelled);

    assertThatThrownBy(() -> runner.run(JOB, 1, false)).isSameAs(cancelled);
    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.RUNNING);
  }

  @Test
  void cancellation_propagatesUnchanged() {
    var cancelled = new CancellationException("shutdown");
    when(sandbox.run(any(), any())).thenThrow(cancelled);

    assertThatThrownBy(() -> runner.run(JOB, 1, false)).isSameAs(cancelled);
    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.RUNNING);
  }

  @Test
  void otherRuntimeException_becomesTransient_withClassAndJobOnly() {
    when(sandbox.run(any(), any())).thenThrow(new IllegalStateException("boom"));

    TransientException thrown =
        catchThrowableOfType(() -> runner.run(JOB, 1, false), TransientException.class);

    assertThat(thrown).isNotNull();
    assertThat(thrown.getCause()).isNull();
    assertThat(thrown.getMessage()).contains("IllegalStateException").contains(JOB);
    assertThat(thrown.getMessage()).doesNotContain("boom");
  }

  @Test
  void tokenNeverLoggedByRunner() {
    when(sandbox.run(any(), any()))
        .thenReturn(new PublishSandboxResult(1, "401 with " + TOKEN, false));

    runner.run(JOB, 1, false);

    assertThat(storedLog()).contains("****").doesNotContain(TOKEN);
    SecretLogs.assertNoSecret(logs.list, TOKEN);
  }

  @Test
  void noTransactionDuringVcsSandboxOrStorage_andClaimCommittedFirst() {
    runner.run(JOB, 1, false);

    assertThat(transactionsDuringIo).isEmpty();
    assertThat(commitsAtSandbox).isGreaterThanOrEqualTo(1);
    assertThat(transactions.commits).isEqualTo(1);
  }

  // helpers

  private PublishJobPlanner plannerWith(List<RegistryPublisher> publishers) {
    return new PublishJobPlanner(
        targets, credentials, projects, runs, configs, releases, sources, publishers);
  }

  private PublishJobRunner runnerFor(PublishJobPlanner planner) {
    return new PublishJobRunner(
        jobs,
        planner,
        new PublishPackageLoader(),
        new PublishLogStore(storage),
        sandbox,
        finisher,
        transactions,
        vcsProvider,
        cipher);
  }

  /** The in-memory VCS, with every call checked for an open transaction. */
  private VcsClient guardedVcs() {
    return mock(
        VcsClient.class,
        (Answer<Object>)
            invocation -> {
              noTransactionDuring("vcs:" + invocation.getMethod().getName());
              try {
                return invocation.getMethod().invoke(vcs, invocation.getArguments());
              } catch (InvocationTargetException e) {
                throw e.getCause();
              }
            });
  }

  private void noTransactionDuring(String call) {
    if (TransactionSynchronizationManager.isActualTransactionActive()) {
      transactionsDuringIo.add(call);
    }
  }

  private void stubRelease(String version) {
    SdkVersion release = releaseOf(version);
    when(releases.findFirstByRunId(RUN)).thenReturn(Optional.of(release));
  }

  private SdkVersion releaseOf(String version) {
    SdkVersion release = mock(SdkVersion.class);
    when(release.getVersion()).thenReturn(version);
    return release;
  }

  private void seed(String repo, String tag, Map<String, String> files) {
    List<CommitFile> commit =
        files.entrySet().stream().map(e -> new CommitFile(e.getKey(), e.getValue())).toList();
    String sha = vcs.commitTree(repo, "main", commit, "seed " + tag).sha();
    vcs.createTag(repo, tag, sha);
  }

  private Object sandboxRuns(InvocationOnMock invocation) throws IOException {
    noTransactionDuring("sandbox");
    commitsAtSandbox = transactions.commits;
    PublishSandboxRequest request = invocation.getArgument(0);
    sent.add(
        new Sent(
            job.getStatus(),
            readTar(Files.newInputStream(request.inputTar())),
            readTar(new ByteArrayInputStream(request.credentialsTar())),
            request));
    return new PublishSandboxResult(0, SUCCESS, false);
  }

  private void assertFailed(String note) {
    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.FAILED);
    assertThat(job.getLogRef()).isEqualTo(LOG_KEY);
    assertThat(storedLog()).isEqualTo(note);
  }

  private String storedLog() {
    return new String(storage.objects.get(LOG_KEY), StandardCharsets.UTF_8);
  }

  private List<String> warnings() {
    return logs.list.stream()
        .filter(e -> e.getLevel() == Level.WARN)
        .map(ILoggingEvent::getFormattedMessage)
        .toList();
  }

  private static String contentOf(List<Entry> entries, String name) {
    return entries.stream()
        .filter(e -> e.name().equals(name))
        .findFirst()
        .map(e -> new String(e.content(), StandardCharsets.UTF_8))
        .orElseThrow();
  }

  private static boolean contains(byte[] haystack, String needle) {
    return new String(haystack, StandardCharsets.UTF_8).contains(needle);
  }

  private static List<Entry> readTar(InputStream raw) throws IOException {
    List<Entry> entries = new ArrayList<>();
    try (TarArchiveInputStream in = new TarArchiveInputStream(raw)) {
      for (TarArchiveEntry e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
        entries.add(new Entry(e.getName(), e.getMode(), in.readAllBytes()));
      }
    }
    return entries;
  }
}
