package dev.emitkit.worker.publish;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.error.TransientException;
import dev.emitkit.common.messaging.PublishJob;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.domain.OutputMode;
import dev.emitkit.domain.PublishCredential;
import dev.emitkit.domain.PublishJobRecord;
import dev.emitkit.domain.PublishJobStatus;
import dev.emitkit.domain.PublishRegistry;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceKind;
import dev.emitkit.domain.storage.StorageException;
import dev.emitkit.vcs.CommitFile;
import dev.emitkit.vcs.error.VcsAuthException;
import dev.emitkit.worker.sandbox.PublishSandboxResult;
import dev.emitkit.worker.sandbox.SandboxInfraException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

class PublishJobRunnerTest extends PublishRunnerTestBase {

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
  void releasedVersionComesFromTheRun_notFromAnSdkVersionRow() {
    runner.run(JOB, 1, false);

    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.SUCCEEDED);
    assertThat(job.getRegistryUrl()).isEqualTo("https://registry.npmjs.org/emitkit-it/1.2.3");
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
    when(run.getSdkVersion()).thenReturn(null);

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
    assertThat(thrown.getMessage())
        .isEqualTo("publish job job1 failed transiently (TransientException/RuntimeException)");
    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.RUNNING);
  }

  @Test
  void transientWrapper_namesClassesOfFailureAndCause_neverTheirMessages() {
    when(sandbox.run(any(), any()))
        .thenThrow(
            new SandboxInfraException("docker " + TOKEN, new IOException("socket " + TOKEN)));

    TransientException thrown =
        catchThrowableOfType(() -> runner.run(JOB, 1, false), TransientException.class);

    assertThat(thrown).isNotNull();
    assertThat(thrown.getCause()).isNull();
    assertThat(thrown.getMessage())
        .isEqualTo("publish job job1 failed transiently (SandboxInfraException/IOException)");
    SecretLogs.assertNoSecret(logs.list, TOKEN);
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
    when(jobs.findById(JOB)).thenReturn(Optional.of(job));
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
    assertThat(thrown.getMessage())
        .isEqualTo("publish job job1 failed transiently (IllegalStateException)");
    assertThat(storage.objects).isEmpty();
    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.RUNNING);
    SecretLogs.assertNoSecret(logs.list, TOKEN);
  }

  @Test
  void storageFailureOnLogUpload_keepsSucceededPublish_andRunsSandboxOnce() {
    storage.failWith(new StorageException("storage down", null));

    runner.run(JOB, 1, false);

    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.SUCCEEDED);
    assertThat(job.getRegistryUrl()).isEqualTo("https://registry.npmjs.org/emitkit-it/1.2.3");
    assertThat(job.getLogRef()).isNull();
    assertThat(sent).hasSize(1);
    verify(sandbox, times(1)).run(any(), any());
    assertThat(warnings()).anyMatch(m -> m.contains(JOB) && m.contains("StorageException"));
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
}
