package dev.emitkit.worker.publish;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.error.TransientException;
import dev.emitkit.common.publish.PublishSecrets;
import dev.emitkit.common.secret.SecretCipher;
import dev.emitkit.common.secret.SecretContext;
import dev.emitkit.domain.PublishCredential;
import dev.emitkit.domain.PublishJobFinisher;
import dev.emitkit.domain.PublishJobRecord;
import dev.emitkit.domain.PublishJobRecordRepository;
import dev.emitkit.domain.PublishJobStatus;
import dev.emitkit.domain.storage.StorageException;
import dev.emitkit.vcs.VcsClient;
import dev.emitkit.vcs.VcsProvider;
import dev.emitkit.vcs.error.VcsNotFoundException;
import dev.emitkit.worker.publish.PublishJobPlanner.Plan;
import dev.emitkit.worker.publish.PublishPackageLoader.Loaded;
import dev.emitkit.worker.sandbox.CancellationToken;
import dev.emitkit.worker.sandbox.PublishSandboxRequest;
import dev.emitkit.worker.sandbox.PublishSandboxResult;
import dev.emitkit.worker.sandbox.PublishSandboxRunner;
import dev.emitkit.worker.sandbox.SecretRedactor;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs one delivery of a publish job: claims the row, reads the package from the release tag, runs
 * the publisher in the sandbox and records the outcome. No database transaction is open while the
 * sandbox runs. Failures become a finished job, or a {@link TransientException} for a retry.
 */
@Component
@ConditionalOnProperty(prefix = "emitkit.publish.sandbox", name = "enabled", havingValue = "true")
class PublishJobRunner {

  private static final Logger LOG = LoggerFactory.getLogger(PublishJobRunner.class);
  static final String PUBLISH_FAILED = "PUBLISH_FAILED";
  static final String SANDBOX_TIMEOUT = "SANDBOX_TIMEOUT";

  private final PublishJobRecordRepository jobs;
  private final PublishJobPlanner planner;
  private final PublishPackageLoader loader;
  private final PublishLogStore logs;
  private final PublishSandboxRunner sandbox;
  private final PublishJobFinisher finisher;
  private final TransactionTemplate transactions;
  private final VcsProvider vcsProvider;
  private final SecretCipher cipher;

  PublishJobRunner(
      PublishJobRecordRepository jobs,
      PublishJobPlanner planner,
      PublishPackageLoader loader,
      PublishLogStore logs,
      PublishSandboxRunner sandbox,
      PublishJobFinisher finisher,
      PlatformTransactionManager transactionManager,
      VcsProvider vcsProvider,
      SecretCipher cipher) {
    this.jobs = jobs;
    this.planner = planner;
    this.loader = loader;
    this.logs = logs;
    this.sandbox = sandbox;
    this.finisher = finisher;
    this.transactions = new TransactionTemplate(transactionManager);
    this.vcsProvider = vcsProvider;
    this.cipher = cipher;
  }

  /** The result of one run: the terminal status and what the job row records. */
  private record Outcome(
      PublishJobStatus status, String registryUrl, String logRef, String failureCode) {}

  /**
   * Runs one delivery of a job. Returns when the job is finished or the delivery is dropped.
   *
   * @throws TransientException when the delivery should be retried
   */
  void run(String jobId, int attempt, boolean redelivered) {
    Optional<PublishJobRecord> claimed = claim(jobId, attempt, redelivered);
    if (claimed.isEmpty()) {
      return;
    }
    PublishJobRecord job = claimed.get();
    Outcome outcome;
    try {
      outcome = execute(job);
    } catch (PermanentPublishException e) {
      outcome = failedBeforeSandbox(job, e.getMessage());
    } catch (CancellationException e) {
      throw e;
    } catch (TransientException e) {
      throw new TransientException(e.code(), transientMessage(jobId), Map.of(), null);
    } catch (AppException e) {
      outcome =
          failedBeforeSandbox(
              job, "publish failed before the sandbox ran: " + e.getClass().getSimpleName());
    } catch (RuntimeException e) {
      // The class name is the only detail kept: the message may carry a secret.
      throw new TransientException(
          ErrorCode.INTERNAL,
          transientMessage(jobId) + " (" + e.getClass().getSimpleName() + ")",
          Map.of(),
          null);
    }
    finisher.finish(
        jobId, outcome.status(), outcome.registryUrl(), outcome.logRef(), outcome.failureCode());
    LOG.info("publish job {} finished as {}", jobId, outcome.status());
  }

  /**
   * Claims the job in one short transaction. A QUEUED job is marked RUNNING. A RUNNING job runs
   * only when this delivery is a retry or a broker redelivery, since the consumer that claimed it
   * may have died. Anything else is dropped.
   */
  private Optional<PublishJobRecord> claim(String jobId, int attempt, boolean redelivered) {
    return transactions.execute(status -> {
      Optional<PublishJobRecord> found = jobs.findByIdForUpdate(jobId);
      if (found.isEmpty()) {
        LOG.warn("publish job {} not found; dropping it", jobId);
        return Optional.empty();
      }
      PublishJobRecord job = found.get();
      if (job.getStatus() == PublishJobStatus.QUEUED) {
        job.markRunning();
        return Optional.of(job);
      }
      if (job.getStatus() == PublishJobStatus.RUNNING && (attempt > 1 || redelivered)) {
        return Optional.of(job);
      }
      LOG.info("publish job {} is {} on delivery {}; dropping it", jobId, job.getStatus(), attempt);
      return Optional.empty();
    });
  }

  /** Reads the package, runs the sandbox and classifies its result. */
  private Outcome execute(PublishJobRecord job) {
    Plan plan = planner.plan(job);
    PublishSecrets secrets = decrypt(plan.credential());
    List<String> secretValues = secretValues(secrets);
    VcsClient vcs = vcsProvider.forProject(plan.createdBy());
    try (Loaded pkg = load(vcs, plan)) {
      plan.publisher().verifyPackage(pkg.dir(), plan.target());
      byte[] credentials =
          PublishPackageLoader.credentialsTar(
              plan.publisher().credentialFiles(secrets, plan.target()));
      PublishSandboxRequest request =
          new PublishSandboxRequest(
              null,
              pkg.inputTar(),
              credentials,
              secretValues,
              plan.publisher().command(plan.target()),
              null);
      PublishSandboxResult result = sandbox.run(request, new CancellationToken());
      String output = SecretRedactor.redact(result.output(), secretValues);
      String logRef = logs.store(plan.orgId(), job.getId(), output);
      if (result.timedOut()) {
        return new Outcome(PublishJobStatus.FAILED, null, logRef, SANDBOX_TIMEOUT);
      }
      PublishOutcome outcome = plan.publisher().classify(result.exitCode(), output);
      PublishJobStatus status = PublishJobStatus.valueOf(outcome.status().name());
      String code = status == PublishJobStatus.FAILED ? PUBLISH_FAILED : null;
      return new Outcome(status, outcome.registryUrl(), logRef, code);
    }
  }

  /** Loads the package at the release tag. A tag that does not exist is a permanent failure. */
  private Loaded load(VcsClient vcs, Plan plan) {
    PublishTarget target = plan.target();
    try {
      return loader.load(vcs, target.repoFullName(), target.tag(), target.packageDir());
    } catch (VcsNotFoundException e) {
      throw new PermanentPublishException(
          "tag " + target.tag() + " not found; merge the pull request first");
    }
  }

  /** Stores a note as the job's log, then fails the job. Used before the sandbox ran. */
  private Outcome failedBeforeSandbox(PublishJobRecord job, String note) {
    String logRef =
        planner
            .orgIdOf(job.getTargetId())
            .map(orgId -> storeNote(orgId, job.getId(), note))
            .orElse(null);
    return new Outcome(PublishJobStatus.FAILED, null, logRef, PUBLISH_FAILED);
  }

  /** A note that cannot be stored is transient, so the job is retried and the note tried again. */
  private String storeNote(String orgId, String jobId, String note) {
    try {
      return logs.store(orgId, jobId, note);
    } catch (StorageException e) {
      throw new TransientException(
          ErrorCode.STORAGE_ERROR, transientMessage(jobId) + " (note not stored)", Map.of(), null);
    }
  }

  private PublishSecrets decrypt(PublishCredential credential) {
    String json =
        cipher.decrypt(
            credential.getSecretEnc(),
            new SecretContext("publish_credentials", "secret_enc", credential.getId()));
    return PublishSecrets.fromJson(json);
  }

  /** Every non-blank secret field, so the sandbox masks each one in its output. */
  private static List<String> secretValues(PublishSecrets secrets) {
    return Stream.of(secrets.token(), secrets.gpgPrivateKey(), secrets.gpgPassphrase())
        .filter(value -> value != null && !value.isBlank())
        .toList();
  }

  private static String transientMessage(String jobId) {
    return "publish job " + jobId + " failed transiently";
  }
}
