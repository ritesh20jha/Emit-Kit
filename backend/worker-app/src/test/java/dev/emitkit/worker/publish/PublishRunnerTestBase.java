package dev.emitkit.worker.publish;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import dev.emitkit.common.publish.PublishSecrets;
import dev.emitkit.common.secret.SecretCipher;
import dev.emitkit.common.secret.SecretContext;
import dev.emitkit.domain.DomainEventPublisher;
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
import dev.emitkit.domain.PublishMode;
import dev.emitkit.domain.PublishRegistry;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceKind;
import dev.emitkit.domain.SpecSourceRepository;
import dev.emitkit.domain.storage.ArtifactStorage;
import dev.emitkit.vcs.CommitFile;
import dev.emitkit.vcs.VcsClient;
import dev.emitkit.vcs.VcsProvider;
import dev.emitkit.vcs.fake.InMemoryVcsClient;
import dev.emitkit.worker.sandbox.CancellationToken;
import dev.emitkit.worker.sandbox.PublishSandboxRequest;
import dev.emitkit.worker.sandbox.PublishSandboxResult;
import dev.emitkit.worker.sandbox.PublishSandboxRunner;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.stubbing.Answer;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Wiring shared by the publish runner tests: record repositories, an in-memory VCS, storage and
 * transactions.
 */
abstract class PublishRunnerTestBase {

  static final String ORG = "org1";
  static final String PROJECT = "proj1";
  static final String RUN = "run1";
  static final String TARGET = "tgt1";
  static final String CREDENTIAL = "cred1";
  static final String JOB = "job1";
  static final String TOKEN = "npm_T0K3N_UNIQUE_9f2c1e";
  static final String CIPHERTEXT = "cipher-text";
  static final String REPO = "acme/api";
  static final String OUT_REPO = "acme/out";
  static final String DIR = ".emitkit/sdk/typescript/";
  static final String TAG = "sdk/v1.2.3";
  static final String VERSION = "1.2.3";
  static final String LOG_KEY = "publish-logs/org1/job1.log";
  static final String PACKAGE_JSON =
      "{\"name\":\"emitkit-it\",\"version\":\"1.2.3\",\"files\":[\"dist\"]}";
  static final String SUCCESS = "+ emitkit-it@1.2.3\n";

  final PublishJobRecordRepository jobs = mock(PublishJobRecordRepository.class);
  final ProjectPublishTargetRepository targets = mock(ProjectPublishTargetRepository.class);
  final PublishCredentialRepository credentials = mock(PublishCredentialRepository.class);
  final ProjectRepository projects = mock(ProjectRepository.class);
  final GenerationRunRepository runs = mock(GenerationRunRepository.class);
  final ProjectConfigRepository configs = mock(ProjectConfigRepository.class);
  final SpecSourceRepository sources = mock(SpecSourceRepository.class);
  final SecretCipher cipher = mock(SecretCipher.class);
  final VcsProvider vcsProvider = mock(VcsProvider.class);
  final PublishSandboxRunner sandbox = mock(PublishSandboxRunner.class);
  final InMemoryVcsClient vcs = new InMemoryVcsClient();
  final RecordingTransactions transactions = new RecordingTransactions();
  final FakeStorage storage = new FakeStorage(this::noTransactionDuring);
  final List<Sent> sent = new ArrayList<>();

  /** Calls made while a transaction was open. Must stay empty. */
  final List<String> transactionsDuringIo = new ArrayList<>();

  final PublishJobRecord job = new PublishJobRecord(JOB, RUN, TARGET);
  final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  final Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
  Level savedLevel;
  Logger wire;
  Level previousWire;

  /** How long a job run is inspected at most. */
  static final Duration INSPECT_FOR = Duration.ofMinutes(2);

  PublishJobPlanner planner;
  PublishJobFinisher finisher;
  PublishJobRunner runner;
  SpecSource source;
  Project project;
  GenerationRun run;
  int commitsAtSandbox = -1;

  /** One request the fake sandbox received, read while its input files still exist. */
  record Sent(
      PublishJobStatus jobStatus,
      List<Entry> input,
      List<Entry> credentials,
      PublishSandboxRequest request) {}

  record Entry(String name, int mode, byte[] content) {}

  /** Marks a transaction as active the way the real manager does, and counts commits. */
  static final class RecordingTransactions implements PlatformTransactionManager {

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

  static final class FakeStorage implements ArtifactStorage {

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
            new PublishRegistryProperties.Npm(npmUrl()),
            new PublishRegistryProperties.Pypi(pypiUrl(), pypiProjectUrl()),
            new PublishRegistryProperties.MavenCentral(
                "https://central.sonatype.com", "https://repo1.maven.org/maven2"));
    planner = plannerWith(publishers(registry));
    finisher =
        spy(new PublishJobFinisher(jobs, targets, projects, mock(DomainEventPublisher.class)));
    runner = runnerFor(planner);

    when(jobs.findByIdForUpdate(JOB)).thenReturn(Optional.of(job));
    when(targets.findById(TARGET))
        .thenReturn(
            Optional.of(
                new ProjectPublishTarget(
                    TARGET, PROJECT, "src1", generator(), CREDENTIAL, PublishMode.ON_MERGE)));
    when(credentials.findById(CREDENTIAL))
        .thenReturn(
            Optional.of(
                new PublishCredential(
                    CREDENTIAL,
                    ORG,
                    registry(),
                    registry().name().toLowerCase(Locale.ROOT),
                    CIPHERTEXT,
                    "{}",
                    "user1")));
    project = mock(Project.class);
    when(project.getOrgId()).thenReturn(ORG);
    when(project.getRepoFullName()).thenReturn(REPO);
    when(project.getCreatedBy()).thenReturn("user1");
    when(projects.findById(PROJECT)).thenReturn(Optional.of(project));
    when(projects.findByIdIncludingDeleted(PROJECT)).thenReturn(Optional.of(project));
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
        .thenReturn(new PublishSecrets(token(), null, null).toJson());
    VcsClient guarded = guardedVcs();
    when(vcsProvider.forProject("user1")).thenReturn(guarded);
    when(sandbox.run(any(PublishSandboxRequest.class), any(CancellationToken.class)))
        .thenAnswer(this::sandboxRuns);

    vcs.createRepo("acme", "api", false);
    seed(REPO, TAG, packageFiles());
  }

  @AfterEach
  void tearDown() {
    root.detachAppender(logs);
    logs.stop();
    root.setLevel(savedLevel);
  }

  /** The token the credential decrypts to. */
  String token() {
    return TOKEN;
  }

  /** The sandbox the runner calls: the mock here, the real stack in the IT. */
  PublishSandboxRunner sandboxRunner() {
    return sandbox;
  }

  /** The npm registry the publisher targets. */
  String npmUrl() {
    return "https://registry.npmjs.org";
  }

  /** The package.json at the release tag. */
  String packageJson() {
    return PACKAGE_JSON;
  }

  /** The publishers the planner knows, built from the registry endpoints. npm by default. */
  List<RegistryPublisher> publishers(PublishRegistryProperties registries) {
    return List.of(new NpmPublisher(registries));
  }

  /** The PyPI upload endpoint the publisher targets. */
  String pypiUrl() {
    return "https://upload.pypi.org/legacy/";
  }

  /** The PyPI project page prefix the publisher links to. */
  String pypiProjectUrl() {
    return "https://pypi.org/project/";
  }

  /** The generator of the target. */
  PublishGenerator generator() {
    return PublishGenerator.TYPESCRIPT;
  }

  /** The registry of the target and of its credential. */
  PublishRegistry registry() {
    return PublishRegistry.NPM;
  }

  /** The package directory at the release tag, with a trailing slash. */
  String packageDir() {
    return DIR;
  }

  /** The package files at the release tag, keyed by their full path. */
  Map<String, String> packageFiles() {
    return Map.of(packageDir() + "package.json", packageJson());
  }

  // helpers

  PublishJobPlanner plannerWith(List<RegistryPublisher> publishers) {
    return new PublishJobPlanner(
        targets, credentials, projects, runs, configs, sources, publishers);
  }

  PublishJobRunner runnerFor(PublishJobPlanner planner) {
    return new PublishJobRunner(
        jobs,
        planner,
        new PublishPackageLoader(),
        new PublishLogStore(storage),
        sandboxRunner(),
        finisher,
        transactions,
        vcsProvider,
        cipher);
  }

  /** The in-memory VCS, with every call checked for an open transaction. */
  VcsClient guardedVcs() {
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

  void noTransactionDuring(String call) {
    if (TransactionSynchronizationManager.isActualTransactionActive()) {
      transactionsDuringIo.add(call);
    }
  }

  /** The version the run was released with, as the run row records it. */
  void stubRelease(String version) {
    when(run.getSdkVersion()).thenReturn(version);
  }

  void seed(String repo, String tag, Map<String, String> files) {
    List<CommitFile> commit =
        files.entrySet().stream().map(e -> new CommitFile(e.getKey(), e.getValue())).toList();
    String sha = vcs.commitTree(repo, "main", commit, "seed " + tag).sha();
    vcs.createTag(repo, tag, sha);
  }

  Object sandboxRuns(InvocationOnMock invocation) throws IOException {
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

  void assertFailed(String note) {
    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.FAILED);
    assertThat(job.getLogRef()).isEqualTo(LOG_KEY);
    assertThat(storedLog()).isEqualTo(note);
  }

  String storedLog() {
    return new String(storage.objects.get(LOG_KEY), StandardCharsets.UTF_8);
  }

  /** The shipped config pins the HTTP wire log to INFO. An IT that runs a job does the same. */
  void pinWireLog() {
    wire = (Logger) LoggerFactory.getLogger("org.apache.hc.client5.http.wire");
    previousWire = wire.getLevel();
    wire.setLevel(Level.INFO);
  }

  void restoreWireLog() {
    wire.setLevel(previousWire);
  }

  /**
   * Runs the job once while {@code configs} is read in a loop, then checks that the containers were
   * seen and that no reading holds the secret or its Base64 form. Only the ITs call this: the
   * readings come from real containers.
   */
  void runJobInspecting(Supplier<List<String>> configs, String secret) throws Exception {
    String encoded = encodedToken(secret);
    var finished = new AtomicBoolean(false);
    List<String> readings;
    try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
      Future<List<String>> inspected = pool.submit(() -> readWhileRunning(configs, finished));
      try {
        runner.run(JOB, 1, false);
      } finally {
        finished.set(true);
      }
      readings = inspected.get(60, TimeUnit.SECONDS);
    }

    assertThat(readings).as("sandbox containers inspected while running").isNotEmpty();
    for (String reading : readings) {
      assertThat(reading).doesNotContain(secret).doesNotContain(encoded);
    }
  }

  /**
   * Reads the configuration of the running sandbox containers until {@code finished} is set, and
   * returns every reading. The read is bounded, so a job that never ends cannot hang the test.
   */
  private static List<String> readWhileRunning(
      Supplier<List<String>> configs, AtomicBoolean finished) throws InterruptedException {
    long deadline = System.nanoTime() + INSPECT_FOR.toNanos();
    List<String> readings = new ArrayList<>();
    while (!finished.get() && System.nanoTime() < deadline) {
      readings.addAll(configs.get());
      Thread.sleep(100);
    }
    return readings;
  }

  static String encodedToken(String secret) {
    return Base64.getEncoder()
        .encodeToString(secret.getBytes(StandardCharsets.UTF_8))
        .replaceAll("=+$", "");
  }

  List<String> warnings() {
    return logs.list.stream()
        .filter(e -> e.getLevel() == Level.WARN)
        .map(ILoggingEvent::getFormattedMessage)
        .toList();
  }

  static String contentOf(List<Entry> entries, String name) {
    return entries.stream()
        .filter(e -> e.name().equals(name))
        .findFirst()
        .map(e -> new String(e.content(), StandardCharsets.UTF_8))
        .orElseThrow();
  }

  static boolean contains(byte[] haystack, String needle) {
    return new String(haystack, StandardCharsets.UTF_8).contains(needle);
  }

  static List<Entry> readTar(InputStream raw) throws IOException {
    List<Entry> entries = new ArrayList<>();
    try (TarArchiveInputStream in = new TarArchiveInputStream(raw)) {
      for (TarArchiveEntry e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
        entries.add(new Entry(e.getName(), e.getMode(), in.readAllBytes()));
      }
    }
    return entries;
  }
}
