# PUB-04 · Publish worker + npm publisher

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Consume publish jobs in the worker, run the registry publisher in the publish sandbox, and publish the npm package for TypeScript SDK tags.

**Lane:** WRK · **Depends on:** [PUB-01](PUB-01-publish-schema-credentials.md), [PUB-03](PUB-03-publish-sandbox.md) · **Size budget:** ~850 changed lines (hard limit 1000) · **Branch:** `ticket/pub-04`

**Spec:** v2 §6.4 (Trigger, Execution, Idempotency), §11 (Verdaccio, log capture); ov §3.1 (secrets never logged) · **Flag:** `DIRECT_PUBLISH` (enqueueing is gated in PUB-07. The worker does not check the flag, because it only sees jobs that the API queued while the flag was on.)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/publish/RegistryPublisher.java` (SPI), `PublishOutcome.java`, `PublishTarget.java`, `PermanentPublishException.java`, `PublishRegistryProperties.java`, `NpmPublisher.java`, `PublishJobRunner.java`, `PublishJobListener.java`, `PublishRetryRouter.java`, `PublishPackageLoader.java`, `PublishWorkerConfig.java` (`@Import(PublishJobFinisher.class)`, enables the properties)
- Create: `backend/domain/src/main/java/dev/emitkit/domain/PublishJobFinisher.java` (the one place that writes a terminal `publish_jobs` status; PUB-07 adds the event emission inside it)
- Modify: `backend/domain/src/main/java/dev/emitkit/domain/PublishJobRecordRepository.java` (`findByIdForUpdate`)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/messaging/RabbitTopologyConfig.java` (publish exchange, queue, retry, DLQ), `WorkerProperties.java` (`publishRetryTtl`, default 30 s)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/OutputLayout.java` only if SRC-04 left it package-private (it must be `public`; PUB-04 reads it from `dev.emitkit.worker.publish`)
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/publish/NpmPublisherTest.java`, `NpmPublisherIT.java` (Testcontainers Verdaccio), `PublishJobRunnerTest.java`, `PublishLogCaptureTest.java` (no Docker), `PublishLogCaptureIT.java` (contains `token_neverLogged`), `PublishTopologyIT.java`, `PublishRegistryAllowlistTest.java`; `backend/domain/src/test/java/dev/emitkit/domain/PublishJobFinisherIT.java`

## Interfaces

- **Consumes:** `Queues.PUBLISH_*`, `PublishJob` message, `PublishJobRecord` and its repo, `ProjectPublishTarget`, `PublishCredential`, `PublishSecrets` (PUB-01); `SecretCipher` with `SecretContext("publish_credentials","secret_enc", credentialId)`; `PublishSandboxRunner`, `PublishSandboxRequest`, `PublishSandboxResult`, `SecretRedactor` and the `emitkit/publisher` image (PUB-03); `SpecSource.tagPrefix("sdk")`, `OutputLayout.outputDir(configOutputDir, source)` (SRC-04); `SdkVersion` (`version`, `runId`); `ProjectConfig.getOutputDir()`; `VcsClient.listBlobShas(repo, ref, prefix)` and `getFile(repo, path, ref)` through the project creator's token source (as `FetchSpecStep` does through `ctx.vcs()`: find how the worker builds a `VcsClient` for a project outside a run, in `worker/vcs`); `ArtifactStorage.put(key, Path)`; `Queues.MAX_ATTEMPTS`; `TransientException`.
- **Produces:**
  - **SPI** `RegistryPublisher`:
    ```java
    public interface RegistryPublisher {
      PublishRegistry registry();
      Map<String, byte[]> credentialFiles(PublishSecrets secrets, PublishTarget target); // packed into credentialsTar, delivered on stdin
      String command(PublishTarget target);                                              // run in /work after the package is unpacked
      PublishOutcome classify(int exitCode, String output);                              // output is already redacted
    }
    public record PublishOutcome(Status status, @Nullable String registryUrl) { public enum Status { SUCCEEDED, FAILED, SKIPPED } }
    public record PublishTarget(String jobId, String orgId, String repoFullName, String tag, String version,
        String packageDir, Map<String, String> credentialMetadata) {}   // credentialMetadata = the credential's metadata JSON (PUB-06 reads it)
    public class PermanentPublishException extends RuntimeException {}  // a publisher or the runner found a configuration problem; the job ends FAILED without a retry; the message never contains a secret
    ```
    `PublishJobRunner` picks the publisher with `Map<PublishRegistry, RegistryPublisher>` built from the `RegistryPublisher` beans (PUB-05 and PUB-06 add theirs); a registry with no publisher fails the job with `PermanentPublishException("no publisher for NPM")`.
  - **Registry URLs are configurable** (`PublishRegistryProperties`, `@ConfigurationProperties("emitkit.publish.registries")`): `npm.url` (default `https://registry.npmjs.org`), `pypi.url` (default `https://upload.pypi.org/legacy/`), `pypi.project-url` (default `https://pypi.org/project/`), `maven-central.url` (default `https://central.sonatype.com`), `maven-central.repo-url` (default `https://repo1.maven.org/maven2`). Only npm is used in this ticket; PUB-05 and PUB-06 read the others. `PublishRegistryAllowlistTest` parses the default hosts and asserts each is in PUB-03's default `PUBLISH_ALLOWLIST` (read from `deploy/sandbox/publish-egress/docker-compose.yml`), so a host added here without the proxy fails the test.
  - **`PublishJobFinisher`** (`@Service` in `dev.emitkit.domain`, registered in the worker by `@Import`): `@Transactional void finish(String jobId, PublishJobStatus status, @Nullable String registryUrl, @Nullable String logRef, @Nullable String failureCode)`. `status` must be terminal (`IllegalArgumentException` otherwise). It loads the row with `findByIdForUpdate`; missing → `AppException(NOT_FOUND)`; already terminal → returns without changing anything (a redelivery or a duplicate runner cannot overwrite the first result). Otherwise it sets `status`, `registryUrl`, `logRef`, `finishedAt = now`. `failureCode` is not stored here; PUB-07 passes it into the `PublishFinished` event. This ticket does not emit events.
  - **Topology** (declared in `rabbitTopology`, next to the generation topology, which stays unchanged): direct exchange `emitkit.publish`; durable `publish.jobs` bound with routing key `publish`; durable `publish.retry` with `x-message-ttl` = `WorkerProperties.publishRetryTtl` (30 s) and dead-letter exchange `emitkit.publish` with routing key `publish` (so a parked job returns to `publish.jobs`); durable `publish.dlq`. `PublishRetryRouter` publishes `new PublishJob(jobId, next)` to the default exchange with routing key `publish.retry` (as `RetryRouter` does for generation) and publishes to `publish.dlq` after `Queues.MAX_ATTEMPTS`. The existing `JacksonJsonMessageConverter` already trusts `dev.emitkit.common.messaging`.
  - **Job lifecycle** on `publish_jobs.status`: `QUEUED → RUNNING → SUCCEEDED | FAILED | SKIPPED`. `registry_url` is set on `SUCCEEDED`. `log_ref` is the artifact key `publish-logs/{orgId}/{jobId}.log`, set on every terminal status once the sandbox ran. `finished_at` is set on a terminal status.
  - **Claim and redelivery** (in `PublishJobRunner`, in one transaction with `findByIdForUpdate`): status `QUEUED` → set `RUNNING` and run. Status `RUNNING` and the delivery is a retry or a broker redelivery (`attempt > 1` or `AmqpHeaders.REDELIVERED`) → run again (the previous consumer died; the registry answers "already published" if it got that far, which ends `SKIPPED`... see `classify`). Status `RUNNING` on a fresh first delivery (a duplicate message) → ack and drop. A terminal status → ack and drop. A missing job → ack and drop with a warning.
  - **What the runner does** per job: load job → target → credential (all by id; the credential's org must equal the project's org, else `PermanentPublishException`); find the `SdkVersion` of the run for `version`; `source = specSources.findById(run.specSourceId)`; `tag = source.tagPrefix("sdk") + version`; `packageDir = OutputLayout.outputDir(config.getOutputDir(), source) + "sdk/typescript/"` for TypeScript (`sdk/python/` and `sdk/java/` or `sdk/kotlin/` for the other publishers, supplied by the publisher through `PublishTarget`/a `packageSubdir()` default method on the SPI). The tag must exist: a `VcsNotFoundException` from `listBlobShas` or `getFile` fails the job with log text `tag <tag> not found; merge the pull request first`. Then decrypt the bundle, load the package, call the sandbox, classify, write the log, finish.
  - **npm rules:** the package is read from the tag with `listBlobShas` and `getFile` (never from a branch), written under a temp dir and packed into `inputTar` with `package.json` at the tar root. Its `package.json` `version` must equal the job's version, otherwise `FAILED` (`PermanentPublishException`). The credential file `npmrc` has one line `//<registry host and path>/:_authToken=<token>` (host taken from `PublishRegistryProperties.npm.url`) and is delivered as `/run/publish/.npmrc`; mode 0600 is set by the sandbox. Command: `npm install --ignore-scripts --no-audit --no-fund && npm run build && npm publish --access public --ignore-scripts --registry <npm.url> --userconfig /run/publish/.npmrc` (the generated package ships `dist/` only through its build, so install and build must run first; the install sends no credentials because it does not read the userconfig). `classify`: exit 0 → `SUCCEEDED` with `registryUrl = <npm.url>/<name>/<version>`; output containing `EPUBLISHCONFLICT` or `previously published versions` or `already present` → `SKIPPED`; anything else, including a bare `E403` (an unauthorised token), `E401` and network errors → `FAILED`.
  - **Failures:** `SandboxInfraException` and `StorageException` from the log upload are transient: the runner rethrows `TransientException`, the listener routes it to `publish.retry`, and after `MAX_ATTEMPTS` the job is finished `FAILED` with code `PUBLISH_RETRIES_EXHAUSTED` and the message goes to the DLQ. `PermanentPublishException` and a non-zero exit are not retried. A timeout (`timedOut`) finishes `FAILED` with `SANDBOX_TIMEOUT`. The log is stored on every terminal path after the sandbox ran, and a short note (`tag not found`, `version mismatch`) is stored when it did not.

## Tasks

### Task 1: Topology, finisher and registry properties

- [ ] **Step 1: Write the failing test**

```java
// PublishTopologyIT (RabbitMQ Testcontainers)
@Test void publishTopology_declaredWithRetryAndDlq() { }
  // exchange emitkit.publish; publish.jobs bound on 'publish'; publish.retry x-message-ttl 30000 and dead-letters to emitkit.publish/publish; publish.dlq exists; the generation queues are unchanged
@Test void retriedJob_returnsToJobsQueueAfterTtl() { }   // publishRetryTtl set to 500 ms in the test; message arrives again on publish.jobs
// PublishJobFinisherIT (domain, Postgres)
@Test void finish_setsTerminalStatusUrlLogAndFinishedAt() { }
@Test void finish_onTerminalJob_changesNothing() { }       // SUCCEEDED then finish(SKIPPED) keeps SUCCEEDED
@Test void finish_withNonTerminalStatus_rejected() { }
@Test void finish_unknownJob_notFound() { }
// PublishRegistryAllowlistTest
@Test void everyDefaultRegistryHost_isInTheProxyAllowlist() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*PublishTopologyIT*' --tests '*PublishRegistryAllowlistTest*' :domain:test --tests '*PublishJobFinisherIT*'`

- [ ] **Step 3: Implement** the declarables, `WorkerProperties.publishRetryTtl`, `PublishRegistryProperties`, `PublishJobFinisher` and `findByIdForUpdate` (`@Lock(PESSIMISTIC_WRITE)`).

- [ ] **Step 4: Run it — expect PASS** (same command)

- [ ] **Step 5: Commit** — `git commit -m "feat(worker): publish topology, finisher and registry config"`

### Task 2: RegistryPublisher SPI and NpmPublisher

- [ ] **Step 1: Write the failing test**

```java
// NpmPublisherTest (unit)
@Test void command_installsBuildsThenPublishesWithUserconfigOnTmpfs() { }   // contains --userconfig /run/publish/.npmrc and --ignore-scripts; no token in the command
@Test void credentialFiles_npmrcHasTokenForTheConfiguredRegistryHost() { }  // host from emitkit.publish.registries.npm.url, also for a Verdaccio URL with a port
@Test void credentialFiles_neverPutTokenInAnyOtherFile() { }
@Test void classify_exit0_isSucceededWithRegistryUrl() { }
@Test void classify_previouslyPublishedVersions_isSkipped() { }
@Test void classify_EPUBLISHCONFLICT_isSkipped() { }
@Test void classify_bareE403Unauthorised_isFailed() { }                     // "E403 ... You do not have permission to publish" must not become SKIPPED
@Test void classify_networkError_isFailed() { }
// NpmPublisherIT (Verdaccio with a pinned full version, attached to the sandbox daemon's emitkit-publish network with alias `verdaccio`;
// the proxy runs with the e2e overlay so `verdaccio` is a plain-HTTP host; registry url http://verdaccio:4873; skipped when no Docker daemon)
@Test void publish_toVerdaccio_succeeds() { }
@Test void secondPublish_sameVersion_isSkipped() { }
@Test void wrongToken_isFailed_notSkipped() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*NpmPublisher*'`

- [ ] **Step 3: Implement** `RegistryPublisher`, `PublishOutcome`, `PublishTarget`, `PermanentPublishException`, and `NpmPublisher` (a `@Component`) per Interfaces.

- [ ] **Step 4: Run it — expect PASS** (same command)

- [ ] **Step 5: Commit** — `git commit -m "feat(worker): registry publisher SPI and npm publisher"`

### Task 3: PublishJobRunner and listener

- [ ] **Step 1: Write the failing test** (`PublishJobRunnerTest`: fake `PublishSandboxRunner`, `InMemoryVcsClient`, fake `ArtifactStorage`, Postgres or in-memory repositories as the other worker tests do)

```java
@Test void queuedJob_runsOnce_setsRunningThenSucceeded() { }
@Test void freshDuplicateDelivery_ofRunningJob_isDropped() { }        // attempt 1, not redelivered: sandbox not called
@Test void redeliveredRunningJob_runsAgain() { }                      // crash recovery
@Test void terminalJob_isDropped() { }
@Test void unknownJob_acksAndLogsWarning() { }
@Test void credentialOfAnotherOrg_failsPermanently() { }
@Test void tagMissing_failsJobWithMergeFirstMessage() { }
@Test void packageVersionMismatch_failsJob() { }
@Test void fetchesFilesAtTheTag_notTheDefaultBranch() { }             // listBlobShas and getFile called with the tag; a file only on main is absent
@Test void usesSourceTagPrefixAndLayout() { }                         // source "billing": tag "billing/sdk/v1.2.3"-style from SpecSource.tagPrefix, dir ".emitkit/billing/sdk/typescript/"
@Test void sandboxInfraError_routedToRetryQueue_withNextAttempt() { } // PublishJob(jobId, 2) sent to publish.retry; job stays RUNNING
@Test void retriesExhausted_finishesFailed_andSendsToDlq() { }        // attempt MAX_ATTEMPTS + 1
@Test void sandboxTimeout_finishesFailed() { }
@Test void nonZeroExit_finishesFailed_noRetry() { }
@Test void logArtifact_writtenUnderPublishLogsKey_onSuccessAndFailure() { }
@Test void credentialsTarGoesOnlyToTheSandboxRequest() { }            // runner never passes the bundle to ArtifactStorage, the log, or the job row
@Test void containerlessFailure_afterCredentialsDecrypted_stillStoresNoSecret() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*PublishJobRunnerTest*'`

- [ ] **Step 3: Implement**
  - `PublishPackageLoader`: lists `listBlobShas(repo, tag, packageDir)`, reads each blob with `getFile(repo, path, tag)` (files are small text; cap at 5 MiB total and 2000 files, else `PermanentPublishException("package is too large")`), writes them with paths relative to `packageDir` into a temp dir, tars it to a temp `inputTar` file, and deletes both afterwards.
  - `PublishJobRunner.run(jobId, attempt, redelivered)`: the flow under *What the runner does*. It decrypts with `SecretContext("publish_credentials","secret_enc", credential.getId())`, parses `PublishSecrets`, and builds `PublishSandboxRequest` with `secretValues` = every non-blank field of the bundle. It passes the sandbox output through `SecretRedactor` again before it is stored. It deletes temp files in `finally`.
  - `PublishJobListener`: `@RabbitListener(queues = Queues.PUBLISH_QUEUE)`, conditional on `emitkit.publish.sandbox.enabled=true`. It follows `GenerationJobListener`: ack after handling, route a `TransientException` through `PublishRetryRouter` (then ack), nack-requeue after a short pause on an unexpected exception. It logs only the job id and the attempt.

- [ ] **Step 4: Run it — expect PASS** (same command)

- [ ] **Step 5: Commit** — `git commit -m "feat(worker): publish job runner and listener"`

### Task 4: Secrets never logged

- [ ] **Step 1: Write the failing test.** `PublishLogCaptureTest` runs without Docker (fake sandbox that echoes the token and the Base64 of the token into its output and then throws once); `PublishLogCaptureIT` is the same scenario against Verdaccio and the real sandbox. The pinned name `token_neverLogged` is in the IT; the unit class has the same test under the name `token_neverLogged_withFakeSandbox`.

```java
private static final String TOKEN = "npm_T0K3N_UNIQUE_9f2c1e";

@Test void token_neverLogged() {
  // attach a ListAppender to the root logger (pattern from WRK07SyntaxCheckTest)
  // run a successful publish with TOKEN as the npm token against Verdaccio
  // assert: no ILoggingEvent has TOKEN (or its Base64) in getFormattedMessage(), any argument, any MDC value, or any throwable message or stack trace
  // assert: the publish_jobs row has no TOKEN; the stored log artifact has no TOKEN; ArtifactStorage received no object containing it except none
  // assert: docker inspect of the publish container (taken while it runs) holds no TOKEN in Env, Cmd, Entrypoint, Binds or Labels (IT only)
}
@Test void failedPublish_tokenMaskedInStoredLog() {
  // make Verdaccio return 401 with the token echoed in the body, run the job
  // assert: the stored log contains **** and not TOKEN
}
@Test void exceptionsFromTheRunner_neverCarryTheToken() {
  // sandbox throws RuntimeException("... " + TOKEN ...): the exception the runner logs or rethrows to the listener has no TOKEN
  // (the runner catches, replaces the message with the exception class and the job id)
}
@Test void publishSecretsToString_isRedacted() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*PublishLogCapture*'`

- [ ] **Step 3: Implement**
  - `PublishJobRunner` passes every secret to the sandbox request's `secretValues`, and passes the output through `SecretRedactor` once more before storing it.
  - It never passes the decrypted bundle to a logger, an exception message or `toString()` (`PublishSecrets.toString()` prints `[redacted]`).
  - Exceptions that may carry request data are caught at the sandbox call and rethrown as a `TransientException` or `PermanentPublishException` with a fixed message and the job id only; the original is not chained when its message could include the credentials tar or the token.
  - No MDC key holds credentials; MDC has only `jobId`.

- [ ] **Step 4: Run it — expect PASS** (same command)

- [ ] **Step 5: Commit** — `git commit -m "test(worker): publish token never reaches logs"`

---

## Done when

- [ ] All tasks above are committed on `ticket/pub-04`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. Verdaccio and RabbitMQ run under Testcontainers.
- [ ] The feature is off by default behind `DIRECT_PUBLISH` and on when the flag is on.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start (PUB-05 uses the SPI).
- [ ] PR description notes that `PublishFinished` is not emitted here (PUB-07 adds it inside `PublishJobFinisher.finish`, which this ticket owns), and that `PublishTarget.credentialMetadata` and `PermanentPublishException` are part of what PUB-05 and PUB-06 consume.
- [ ] A credential reaches the publish container only on stdin and lives only on `/run/publish` tmpfs: no environment variable, log line, exception message, DB row or object-storage key holds it (Task 4).
