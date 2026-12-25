package dev.emitkit.worker.publish;

import static dev.emitkit.worker.publish.SecretLogs.assertNoSecret;
import static dev.emitkit.worker.publish.SecretLogs.assertNoSecretInChain;
import static dev.emitkit.worker.publish.SecretLogs.assertNoSecretInFields;
import static dev.emitkit.worker.publish.SecretLogs.assertNoSecretInObjects;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.rabbitmq.client.Channel;
import dev.emitkit.common.error.TransientException;
import dev.emitkit.common.messaging.PublishJob;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.common.publish.PublishSecrets;
import dev.emitkit.domain.PublishJobRecord;
import dev.emitkit.domain.PublishJobStatus;
import dev.emitkit.domain.storage.StorageException;
import dev.emitkit.vcs.error.VcsAuthException;
import dev.emitkit.worker.sandbox.CancellationToken;
import dev.emitkit.worker.sandbox.PublishSandboxRequest;
import dev.emitkit.worker.sandbox.PublishSandboxResult;
import dev.emitkit.worker.sandbox.SandboxInfraException;
import java.io.IOException;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

/**
 * The token never reaches a log line, a stored object, a job row, an exception the runner throws,
 * or a message the listener sends, whatever the sandbox does. The sandbox is a mock here, so the
 * runner's own redaction is what these tests exercise.
 */
class PublishLogCaptureTest extends PublishRunnerTestBase {

  /** The token as Base64 with its padding, as a shell's base64 tool prints it. */
  private static final String ENCODED_PADDED =
      Base64.getEncoder().encodeToString(TOKEN.getBytes(UTF_8));

  private static final String ENCODED = ENCODED_PADDED.replaceAll("=+$", "");
  private static final String SUCCESS_OUTPUT = "+ emitkit-it@1.2.3\n";

  @Test
  void token_neverLogged_withFakeSandbox() {
    doReturn(
            new PublishSandboxResult(
                0, "echo " + TOKEN + " " + ENCODED_PADDED + "\n" + SUCCESS_OUTPUT, false))
        .when(sandbox)
        .run(any(), any());

    runner.run(JOB, 1, false);

    var request = ArgumentCaptor.forClass(PublishSandboxRequest.class);
    verify(sandbox).run(request.capture(), any(CancellationToken.class));
    assertThat(request.getValue().secretValues()).isEqualTo(List.of(TOKEN));
    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.SUCCEEDED);
    assertThat(storedLog()).contains("****").doesNotContain(TOKEN);

    var second = new PublishJobRecord("job2", RUN, TARGET);
    when(jobs.findByIdForUpdate("job2")).thenReturn(Optional.of(second));
    doThrow(new IllegalStateException("create failed with " + TOKEN + " " + ENCODED))
        .when(sandbox)
        .run(any(), any());

    Throwable thrown = catchThrowable(() -> runner.run("job2", 1, false));

    assertThat(thrown)
        .isInstanceOf(TransientException.class)
        .hasMessage("publish job job2 failed transiently (IllegalStateException)");
    assertThat(thrown.getCause()).isNull();
    assertNoSecretInChain(thrown, TOKEN);
    assertThat(second.getStatus()).isEqualTo(PublishJobStatus.RUNNING);
    assertNoSecret(logs.list, TOKEN);
    assertNoSecretInFields(job, TOKEN);
    assertNoSecretInFields(second, TOKEN);
    assertNoSecretInObjects(storage.objects.values(), TOKEN);
  }

  @Test
  void failedPublish_tokenMaskedInStoredLog() {
    doReturn(
            new PublishSandboxResult(
                1,
                "npm error code E401\nnpm error Unauthorized " + TOKEN + " " + ENCODED + "\n",
                false))
        .when(sandbox)
        .run(any(), any());

    runner.run(JOB, 1, false);

    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.FAILED);
    assertThat(job.getLogRef()).isEqualTo(LOG_KEY);
    assertThat(storedLog()).contains("****").doesNotContain(TOKEN);
    assertNoSecret(logs.list, TOKEN);
    assertNoSecretInFields(job, TOKEN);
    assertNoSecretInObjects(storage.objects.values(), TOKEN);
  }

  @Test
  void exceptionsFromTheRunner_neverCarryTheToken() {
    String secret = TOKEN + " " + ENCODED;
    var cause = new IOException("socket echoed " + secret);
    var suppressed = new IllegalStateException("cleanup " + secret);
    var runtime = new IllegalStateException("sandbox said " + secret, cause);
    runtime.addSuppressed(suppressed);
    var infra = new SandboxInfraException("socket " + secret, new IOException(secret));

    List<Throwable> thrown = List.of(failedRun("job2", runtime), failedRun("job3", infra));

    for (Throwable failure : thrown) {
      assertThat(failure).isInstanceOf(TransientException.class);
      assertNoSecretInChain(failure, TOKEN);
      assertThat(failure.getCause()).isNull();
    }
    assertNoSecret(logs.list, TOKEN);
  }

  @Test
  void vcsFailureWithToken_noteHoldsNoToken() {
    vcs.failNext("listBlobShas", new VcsAuthException("token " + TOKEN + " expired"));

    runner.run(JOB, 1, false);

    assertFailed("publish failed before the sandbox ran: VcsAuthException");
    assertNoSecret(logs.list, TOKEN);
    assertNoSecretInFields(job, TOKEN);
  }

  @Test
  void storageFailureWithToken_keepsSucceededPublish_andWarnHoldsNoToken() {
    storage.failWith(new StorageException("bucket refused " + TOKEN + " " + ENCODED, null));

    runner.run(JOB, 1, false);

    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.SUCCEEDED);
    assertThat(job.getRegistryUrl()).isEqualTo("https://registry.npmjs.org/emitkit-it/1.2.3");
    assertThat(job.getLogRef()).isNull();
    verify(sandbox, times(1)).run(any(), any());
    assertThat(warnings()).anyMatch(m -> m.contains(JOB) && m.contains("StorageException"));
    assertThat(warnings()).noneMatch(m -> m.contains(TOKEN) || m.contains(ENCODED));
    assertNoSecret(logs.list, TOKEN);
    assertNoSecretInFields(job, TOKEN);
  }

  @Test
  void publishSecretsToString_isRedacted() {
    var secrets =
        new PublishSecrets(TOKEN, "-----BEGIN PGP PRIVATE KEY BLOCK-----", "passphrase-value");
    var request =
        new PublishSandboxRequest(
            "image", null, new byte[0], List.of(TOKEN), "npm publish", Duration.ofSeconds(5));

    assertThat(secrets.toString()).isEqualTo("PublishSecrets[redacted]");
    assertThat(request.toString()).doesNotContain(TOKEN);
  }

  @Test
  void retriesExhausted_noteAndDlqBody_carryNoToken() throws IOException {
    doThrow(new IllegalStateException("boom " + TOKEN)).when(sandbox).run(any(), any());
    when(jobs.findById(JOB)).thenReturn(Optional.of(job));
    RabbitTemplate rabbit = mock(RabbitTemplate.class);
    var router =
        new PublishRetryRouter(jobs, planner, new PublishLogStore(storage), finisher, rabbit);
    var listener = new PublishJobListener(runner, router, Duration.ZERO);
    Channel channel = mock(Channel.class);

    listener.onJob(new PublishJob(JOB, Queues.MAX_ATTEMPTS), channel, 7L, false);

    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.FAILED);
    assertThat(job.getLogRef()).isEqualTo(LOG_KEY);
    assertThat(storedLog())
        .isEqualTo(
            "publish gave up after 3 attempts: publish job job1 failed transiently"
                + " (IllegalStateException)");
    ArgumentCaptor<Object> dlq = ArgumentCaptor.forClass(Object.class);
    verify(rabbit).convertAndSend(eq(""), eq(Queues.PUBLISH_DLQ), dlq.capture());
    assertThat(dlq.getValue()).isEqualTo(new PublishJob(JOB, Queues.MAX_ATTEMPTS));
    assertThat(dlq.getValue().toString()).doesNotContain(TOKEN);
    assertNoSecret(logs.list, TOKEN);
    assertNoSecretInFields(job, TOKEN);
    assertNoSecretInObjects(storage.objects.values(), TOKEN);
  }

  @Test
  void listenerRequeue_logsClassOnly_withoutToken() throws IOException {
    doThrow(new IllegalStateException("boom " + TOKEN)).when(sandbox).run(any(), any());
    when(jobs.findById(JOB)).thenReturn(Optional.of(job));
    RabbitTemplate rabbit = mock(RabbitTemplate.class);
    doThrow(new IllegalStateException("broker refused " + TOKEN))
        .when(rabbit)
        .convertAndSend(eq(""), eq(Queues.PUBLISH_RETRY_QUEUE), any(PublishJob.class));
    var router =
        new PublishRetryRouter(jobs, planner, new PublishLogStore(storage), finisher, rabbit);
    var listener = new PublishJobListener(runner, router, Duration.ZERO);
    Channel channel = mock(Channel.class);

    listener.onJob(new PublishJob(JOB, 1), channel, 9L, false);

    verify(channel).basicNack(9L, false, true);
    assertThat(logs.list).anyMatch(e -> e.getFormattedMessage().contains("IllegalStateException"));
    assertNoSecret(logs.list, TOKEN);
    assertNoSecretInFields(job, TOKEN);
  }

  /**
   * Runs one delivery whose sandbox throws {@code failure}, on a new job, and returns what the
   * runner threw.
   */
  private Throwable failedRun(String id, RuntimeException failure) {
    when(jobs.findByIdForUpdate(id)).thenReturn(Optional.of(new PublishJobRecord(id, RUN, TARGET)));
    doThrow(failure).when(sandbox).run(any(), any());
    return catchThrowable(() -> runner.run(id, 1, false));
  }
}
