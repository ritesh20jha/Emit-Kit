# PUB-04 · Publish worker + npm publisher

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Consume publish jobs in the worker, run the registry publisher in the publish sandbox, and publish the npm package for TypeScript SDK tags.

**Lane:** WRK · **Depends on:** [PUB-01](PUB-01-publish-schema-credentials.md), [PUB-03](PUB-03-publish-sandbox.md) · **Size budget:** ~850 changed lines (hard limit 1000) · **Branch:** `ticket/pub-04`

**Spec:** v2 §6.4 (Trigger, Execution, Idempotency), §11 (Verdaccio, log capture); ov §3.1 (secrets never logged) · **Flag:** `DIRECT_PUBLISH` (enqueueing is gated in PUB-07. The worker does not check the flag, because it only sees jobs that the API queued while the flag was on.)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/publish/RegistryPublisher.java` (SPI), `PublishOutcome.java`, `PublishTarget.java`, `NpmPublisher.java`, `PublishJobRunner.java`, `PublishJobListener.java`, `PublishPackageLoader.java`
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/messaging/RabbitTopologyConfig.java` (publish exchange, queue, retry, DLQ)
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/publish/NpmPublisherTest.java`, `NpmPublisherIT.java` (Testcontainers Verdaccio), `PublishJobRunnerTest.java`, `PublishLogCaptureIT.java` (contains `token_neverLogged`), `PublishTopologyIT.java`

## Interfaces

- **Consumes:** `Queues.PUBLISH_*`, `PublishJob` message (PUB-01); `PublishJobRecord` and its repo, `ProjectPublishTarget`, `PublishCredential` (PUB-01); `PublishSecrets` (PUB-01); `SecretCipher` with `SecretContext("publish_credentials","secret_enc", id)`; `PublishSandboxRunner` and `PublishSandboxRequest` (PUB-03); `VcsClient.listBlobShas(repo, tag, prefix)` and `VcsClient.getFile(repo, path, ref)`; `ArtifactStorage.put(key, Path)`; `RunLogger.mask(...)`; `Queues.MAX_ATTEMPTS`; `SdkVersion` for the expected version.
- **Produces:**
  - **SPI** `RegistryPublisher`:
    ```java
    public interface RegistryPublisher {
      PublishRegistry registry();
      Map<String, byte[]> credentialFiles(PublishSecrets secrets, PublishTarget target); // packed into credentialsTar
      String command(PublishTarget target);                                              // run in /work, after unpacking
      PublishOutcome classify(int exitCode, String output);                              // output is already redacted
    }
    public record PublishOutcome(Status status, String registryUrl) { public enum Status { SUCCEEDED, FAILED, SKIPPED } }
    public record PublishTarget(String jobId, String orgId, String repoFullName, String tag, String version, String packageDir) {}
    ```
  - **Topology** (declared by `RabbitTopologyConfig`): direct exchange `emitkit.publish`; durable `publish.jobs` bound with routing key `publish`, dead-lettering to `emitkit.publish` / `publish` on reject → retry queue `publish.retry` (TTL 30 s, dead-letters back to `publish.jobs`); DLQ `publish.dlq` for attempts above `Queues.MAX_ATTEMPTS`.
  - **Job lifecycle** on `publish_jobs.status`: `QUEUED → RUNNING → SUCCEEDED | FAILED | SKIPPED`. `registry_url` is set on `SUCCEEDED`. `log_ref` is the artifact key `publish-logs/{orgId}/{jobId}.log`, always set once the job runs. `finished_at` is set on a terminal status.
  - **npm rules:** the package is `sdk/typescript` under the target's package directory, read from the tag with `listBlobShas` and `getFile`. Its `package.json` version must equal the job's version, otherwise `FAILED`. Credential file `npmrc` has `//registry.npmjs.org/:_authToken=<token>` and is delivered as `.npmrc`. Command: `npm publish --access public --userconfig /run/publish/.npmrc`. Output containing `E403` or `EPUBLISHCONFLICT` → `SKIPPED`. Exit 0 → `SUCCEEDED` with `registry_url = https://registry.npmjs.org/<name>/<version>`.

## Tasks

### Task 1: Topology

- [ ] **Step 1: Write the failing test** (`PublishTopologyIT`, RabbitMQ Testcontainers)

```java
@Test void publishTopology_declaredWithRetryAndDlq() { }
  // exchange emitkit.publish, queue publish.jobs bound on 'publish', publish.retry TTL 30000 dead-letters back, publish.dlq exists
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*PublishTopologyIT*'`

- [ ] **Step 3: Implement** — add the declarables to the existing `rabbitTopology` bean in `RabbitTopologyConfig`, next to the generation topology. Do not change the generation queues.

- [ ] **Step 4: Run it — expect PASS** (same command)

- [ ] **Step 5: Commit** — `git commit -m "feat(worker): publish queues, retry and DLQ topology"`

### Task 2: RegistryPublisher SPI and NpmPublisher

- [ ] **Step 1: Write the failing test**

```java
// NpmPublisherTest (unit)
@Test void command_usesUserconfigOnTmpfs() { }        // contains --userconfig /run/publish/.npmrc, no token in command
@Test void credentialFiles_npmrcHasTokenForDefaultRegistry() { }
@Test void classify_E403_isSkipped() { }
@Test void classify_exit0_isSucceeded() { }
@Test void classify_otherError_isFailed() { }
// NpmPublisherIT (Verdaccio via Testcontainers, sandbox proxy allowlist includes the Verdaccio alias)
@Test void publish_toVerdaccio_succeeds() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*NpmPublisher*'`

- [ ] **Step 3: Implement**
  - `RegistryPublisher`, `PublishOutcome`, `PublishTarget` as in Produces.
  - `NpmPublisher` is a `@Component` in `dev.emitkit.worker.publish`.
  - Verdaccio IT pins `verdaccio/verdaccio` to a full version constant in the test.

- [ ] **Step 4: Run it — expect PASS** (same command)

- [ ] **Step 5: Commit** — `git commit -m "feat(worker): registry publisher SPI and npm publisher"`

### Task 3: PublishJobRunner and listener

- [ ] **Step 1: Write the failing test** (`PublishJobRunnerTest`, sandbox and VCS mocked)

```java
@Test void job_runsOnce_setsRunningThenSucceeded() { }
@Test void unknownTarget_failsJob() { }
@Test void packageVersionMismatch_failsJob() { }
@Test void fetchesFilesAtTaggedCommit() { }                  // listBlobShas + getFile on the tag, not on main
@Test void transientSandboxInfraError_routedToRetry() { }    // SandboxInfraException → rethrow as TransientException
@Test void redeliveredJob_secondPublishSkipped() { }         // second run gets E403 → SKIPPED, no second version
@Test void logArtifact_writtenUnderPublishLogsKey() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*PublishJobRunnerTest*'`

- [ ] **Step 3: Implement**
  - `PublishPackageLoader`: walks `listBlobShas(repo, tag, "<outputDir>sdk/typescript/")`, calls `getFile` for each blob, and writes them under a temp dir. Then it packs them into `inputTar`.
  - `PublishJobRunner.run(jobId, attempt)`: load the job and its target and credential. Set `RUNNING`. Decrypt the bundle with `SecretContext("publish_credentials","secret_enc", credential.getId())` and parse it as `PublishSecrets`. Load the package. Pack the `credentialFiles` into a tar. Call `PublishSandboxRunner.run` with `secretValues` = every non-blank secret field. Call `classify`. Store the redacted output with `ArtifactStorage.put("publish-logs/{orgId}/{jobId}.log", file)`. Set the terminal status.
  - `PublishJobListener`: `@RabbitListener(queues = Queues.PUBLISH_QUEUE)`. It follows `GenerationJobListener`: ack on success, route transient failures to `publish.retry`, and dead-letter after `MAX_ATTEMPTS`.

- [ ] **Step 4: Run it — expect PASS** (same command)

- [ ] **Step 5: Commit** — `git commit -m "feat(worker): publish job runner and listener"`

### Task 4: Secrets never logged

- [ ] **Step 1: Write the failing test** (`PublishLogCaptureIT`, the pinned test)

```java
private static final String TOKEN = "npm_T0K3N_UNIQUE_9f2c1e";

@Test void token_neverLogged() {
  // attach a ListAppender to the root logger (pattern from WRK07SyntaxCheckTest)
  // run a successful publish with TOKEN as the npm token against Verdaccio
  // assert: no ILoggingEvent has TOKEN in getFormattedMessage(), any argument, or any throwable message
  // assert: publish_jobs row has no TOKEN; the log artifact has no TOKEN; the RunLogger lines have no TOKEN
}
@Test void failedPublish_tokenMaskedInStoredLog() {
  // make Verdaccio return 401 with the token echoed in the body, run the job
  // assert: the stored log contains **** and not TOKEN
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*PublishLogCaptureIT*'`

- [ ] **Step 3: Implement**
  - `PublishJobRunner` registers each secret value with `RunLogger.mask(...)` before running the sandbox.
  - Wrap the sandbox output through the same mask before it is stored or logged.
  - Never pass the decrypted bundle to a logger, an exception message or `toString()`. `PublishSecrets` overrides `toString()` to print `[redacted]`.

- [ ] **Step 4: Run it — expect PASS** (same command)

- [ ] **Step 5: Commit** — `git commit -m "test(worker): publish token never reaches logs"`

---

## Done when

- [ ] All tasks above are committed on `ticket/pub-04`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. Verdaccio and RabbitMQ run under Testcontainers.
- [ ] The feature is off by default behind `DIRECT_PUBLISH` and on when the flag is on.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start (PUB-05 uses the SPI).
- [ ] PR description notes that `PublishFinished` is not emitted here. PUB-07 owns it.
