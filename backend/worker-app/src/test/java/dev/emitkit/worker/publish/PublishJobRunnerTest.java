package dev.emitkit.worker.publish;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.PlatformTransactionManager;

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
  private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
  private final PublishSandboxRunner sandbox = mock(PublishSandboxRunner.class);
  private final InMemoryVcsClient vcs = new InMemoryVcsClient();
  private final FakeStorage storage = new FakeStorage();
  private final List<Sent> sent = new ArrayList<>();
  private final PublishJobRecord job = new PublishJobRecord(JOB, RUN, TARGET);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private final Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);

  private PublishJobPlanner planner;
  private PublishJobFinisher finisher;
  private PublishJobRunner runner;
  private SpecSource source;
  private Project project;
  private GenerationRun run;

  /** One request the fake sandbox received, read while its input files still exist. */
  private record Sent(
      PublishJobStatus jobStatus,
      List<Entry> input,
      List<Entry> credentials,
      PublishSandboxRequest request) {}

  private record Entry(String name, int mode, byte[] content) {}

  @BeforeEach
  void setUp() {
    logs.start();
    root.addAppender(logs);
    var registry =
        new dev.emitkit.worker.publish.PublishRegistryProperties(
            new dev.emitkit.worker.publish.PublishRegistryProperties.Npm(
                "https://registry.npmjs.org"),
            new dev.emitkit.worker.publish.PublishRegistryProperties.Pypi(
                "https://upload.pypi.org/legacy/", "https://pypi.org/project/"),
            new dev.emitkit.worker.publish.PublishRegistryProperties.MavenCentral(
                "https://central.sonatype.com", "https://repo1.maven.org/maven2"));
    planner =
        new PublishJobPlanner(
            targets,
            credentials,
            projects,
            runs,
            configs,
            releases,
            sources,
            List.of(new NpmPublisher(registry)));
    finisher = spy(new PublishJobFinisher(jobs));
    runner =
        new PublishJobRunner(
            jobs,
            planner,
            new PublishPackageLoader(),
            new PublishLogStore(storage),
            sandbox,
            finisher,
            transactions,
            vcsProvider,
            cipher);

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
    SdkVersion release = mock(SdkVersion.class);
    when(release.getVersion()).thenReturn(VERSION);
    when(releases.findFirstByRunId(RUN)).thenReturn(Optional.of(release));
    source =
        new SpecSource(
            null, PROJECT, "Default", "default", SpecSourceKind.REPO_FILE, "openapi.yaml", null);
    when(sources.findById("src1")).thenReturn(Optional.of(source));
    when(cipher.decrypt(eq(CIPHERTEXT), any(SecretContext.class)))
        .thenReturn(new PublishSecrets(TOKEN, null, null).toJson());
    when(vcsProvider.forProject("user1")).thenReturn(vcs);
    when(sandbox.run(any(PublishSandboxRequest.class), any(CancellationToken.class)))
        .thenAnswer(this::sandboxRuns);

    vcs.createRepo("acme", "api", false);
    seed(TAG, Map.of(DIR + "package.json", PACKAGE_JSON));
  }

  @AfterEach
  void tearDown() {
    root.detachAppender(logs);
    logs.stop();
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
    seed("sdk/v1.2.4", Map.of(DIR + "package.json", PACKAGE_JSON.replace("1.2.3", "2.0.0")));
    stubRelease("1.2.4");

    runner.run(JOB, 1, false);

    assertFailed("package.json version 2.0.0 does not match release 1.2.4");
  }

  @Test
  void emptyPackage_failsJobPermanently() {
    vcs.createRepo("acme", "empty", false);
    when(project.getRepoFullName()).thenReturn("acme/empty");
    String sha =
        vcs.commitTree("acme/empty", "main", List.of(new CommitFile("README.md", "hello")), "seed")
            .sha();
    vcs.createTag("acme/empty", "sdk/v1.2.5", sha);
    stubRelease("1.2.5");

    runner.run(JOB, 1, false);

    assertFailed("no package at " + DIR + " in sdk/v1.2.5");
  }

  @Test
  void fetchesFilesAtTheTag_notTheDefaultBranch() {
    vcs.commitTree(
        REPO,
        "main",
        List.of(new CommitFile(DIR + "main-only.ts", "export const leak = 1;")),
        "main only");

    runner.run(JOB, 1, false);

    List<String> names = sent.getFirst().input().stream().map(Entry::name).toList();
    assertThat(names).containsExactly("package.json");
  }

  @Test
  void usesSourceTagPrefixAndLayout() {
    SpecSource billing =
        new SpecSource(
            null, PROJECT, "Billing", "billing", SpecSourceKind.REPO_FILE, "x.yaml", null);
    when(sources.findById("src1")).thenReturn(Optional.of(billing));
    seed(
        "billing/sdk/v1.2.3",
        Map.of(
            ".emitkit/billing/sdk/typescript/package.json",
            PACKAGE_JSON.replace("\"files\"", "\"description\":\"billing\",\"files\"")));

    runner.run(JOB, 1, false);

    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.SUCCEEDED);
    String pkg = new String(sent.getFirst().input().getFirst().content(), StandardCharsets.UTF_8);
    assertThat(pkg).contains("\"description\":\"billing\"");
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
        org.assertj.core.api.Assertions.catchThrowableOfType(
            () -> runner.run(JOB, 1, false), TransientException.class);

    assertThat(thrown).isNotNull();
    assertThat(thrown.getCause()).isNull();
    assertThat(thrown.getMessage()).contains(JOB);
    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.RUNNING);
  }

  @Test
  void sandboxInfraError_routedToRetryQueue_withNextAttempt() {
    when(sandbox.run(any(), any()))
        .thenThrow(new SandboxInfraException("docker is down", new IOException("socket")));
    var rabbit = mock(org.springframework.amqp.rabbit.core.RabbitTemplate.class);
    var router =
        new PublishRetryRouter(jobs, planner, new PublishLogStore(storage), finisher, rabbit);

    TransientException failure =
        org.assertj.core.api.Assertions.catchThrowableOfType(
            () -> runner.run(JOB, 1, false), TransientException.class);
    router.route(new PublishJob(JOB, 1), failure);

    verify(rabbit).convertAndSend("", Queues.PUBLISH_RETRY_QUEUE, new PublishJob(JOB, 2));
    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.RUNNING);
  }

  @Test
  void retriesExhausted_finishesFailed_andSendsToDlq() {
    when(sandbox.run(any(), any())).thenThrow(new SandboxInfraException("docker is down", null));
    var rabbit = mock(org.springframework.amqp.rabbit.core.RabbitTemplate.class);
    var router =
        new PublishRetryRouter(jobs, planner, new PublishLogStore(storage), finisher, rabbit);

    TransientException failure =
        org.assertj.core.api.Assertions.catchThrowableOfType(
            () -> runner.run(JOB, 1, false), TransientException.class);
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
  }

  @Test
  void containerlessFailure_afterCredentialsDecrypted_stillStoresNoSecret() {
    when(sandbox.run(any(), any()))
        .thenThrow(new IllegalStateException("create failed with " + TOKEN));

    TransientException thrown =
        org.assertj.core.api.Assertions.catchThrowableOfType(
            () -> runner.run(JOB, 1, false), TransientException.class);

    assertThat(thrown).isNotNull();
    assertThat(thrown.getCause()).isNull();
    assertThat(thrown.getMessage()).doesNotContain(TOKEN);
    assertThat(storage.objects).isEmpty();
    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.RUNNING);
  }

  @Test
  void storageFailureOnLogUpload_isTransient_andJobStaysRunning() {
    storage.failWith(new StorageException("storage down", null));

    assertThatThrownBy(() -> runner.run(JOB, 1, false)).isInstanceOf(TransientException.class);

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
        org.assertj.core.api.Assertions.catchThrowableOfType(
            () -> runner.run(JOB, 1, false), TransientException.class);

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

    assertThat(warningsAndErrors()).noneMatch(m -> m.contains(TOKEN));
    assertThat(storedLog()).contains("****").doesNotContain(TOKEN);
  }

  // helpers

  private void stubRelease(String version) {
    SdkVersion release = releaseOf(version);
    when(releases.findFirstByRunId(RUN)).thenReturn(Optional.of(release));
  }

  private SdkVersion releaseOf(String version) {
    SdkVersion release = mock(SdkVersion.class);
    when(release.getVersion()).thenReturn(version);
    return release;
  }

  private void seed(String tag, Map<String, String> files) {
    List<CommitFile> commit =
        files.entrySet().stream().map(e -> new CommitFile(e.getKey(), e.getValue())).toList();
    String sha = vcs.commitTree(REPO, "main", commit, "seed " + tag).sha();
    vcs.createTag(REPO, tag, sha);
  }

  private Object sandboxRuns(org.mockito.invocation.InvocationOnMock inv) throws IOException {
    PublishSandboxRequest request = inv.getArgument(0);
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
        .filter(e -> e.getLevel().toString().equals("WARN"))
        .map(ILoggingEvent::getFormattedMessage)
        .toList();
  }

  private List<String> warningsAndErrors() {
    return logs.list.stream()
        .filter(e -> e.getLevel().toInt() >= ch.qos.logback.classic.Level.WARN_INT)
        .map(ILoggingEvent::getFormattedMessage)
        .toList();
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

  /** Keeps every stored object's bytes. A failure is thrown on each put once set. */
  private static final class FakeStorage implements ArtifactStorage {

    final Map<String, byte[]> objects = new java.util.LinkedHashMap<>();
    private RuntimeException failure;

    void failWith(RuntimeException error) {
      failure = error;
    }

    @Override
    public void put(String key, Path file) {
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
    public List<String> listOlderThan(String prefix, Instant cutoff) {
      throw new UnsupportedOperationException("listOlderThan");
    }
  }
}
