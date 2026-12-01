# SRC-07 · Spec from URL in the pipeline + no-change short-circuit

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The worker fetches a `kind=URL` spec through the SSRF-safe fetcher, and ends a run as `SUCCESS` with "no changes" when the content matches the source's last successful snapshot.

**Lane:** WRK · **Depends on:** [SRC-04](SRC-04-worker-per-source.md), [SRC-06](SRC-06-ssrf-safe-fetcher.md) · **Size budget:** ~550 changed lines (hard limit 1000) · **Branch:** `ticket/src-07`

**Spec:** v2 §3 (Spec from URL), §5.1 (`skip_if_unchanged`) · **Flag:** `SPEC_URL` gates *creating and editing* URL sources in the API (SRC-02). The worker has no flag check: it has no dependency on FLAG-01, and an existing URL source keeps fetching until it is deleted. The REPO_FILE path is unchanged.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/UrlSpecFetcher.java`, `backend/worker-app/src/main/java/dev/emitkit/worker/steps/ContentHash.java`
- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/config/SpecFetchConfig.java` (the `SafeHttpFetcher` bean; nothing builds one yet. E2E-01 later adds the test-only host list here)
- Modify:
  - `backend/worker-app/src/main/java/dev/emitkit/worker/steps/FetchSpecStep.java` (branch on `ctx.source().getKind()`; the no-change check; two new constructor parameters)
  - `backend/worker-app/src/main/java/dev/emitkit/worker/steps/FetchOutput.java` (`commitSha` becomes `@Nullable`)
  - `backend/worker-app/src/main/java/dev/emitkit/worker/steps/ParseSpecStep.java` (use `ContentHash.sha256Hex`; the private copy moves. Also the two `Map.of("commitSha", commitSha)` calls, which throw `NullPointerException` for a null sha, become `new FetchOutput(commitSha, null)`)
  - `backend/worker-app/src/main/java/dev/emitkit/worker/pipeline/StepResult.java` (add `Done`)
  - `backend/worker-app/src/main/java/dev/emitkit/worker/pipeline/PipelineRunner.java` (handle `Done`; `run(runId, skipIfUnchanged)`), `RunContext.java` (second constructor, `skipIfUnchanged()`), `backend/worker-app/src/main/java/dev/emitkit/worker/messaging/GenerationJobListener.java` (pass `job.skipIfUnchanged()`)
  - `backend/common/src/main/java/dev/emitkit/common/messaging/GenerationJob.java` (add `skipIfUnchanged` and `withAttempt`)
  - `backend/worker-app/src/main/java/dev/emitkit/worker/messaging/RetryRouter.java` (`retry` publishes `job.withAttempt(next)` so a retry keeps `specSourceId` and `skipIfUnchanged`)
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/steps/SRC07SpecFromUrlTest.java`, `backend/worker-app/src/test/java/dev/emitkit/worker/pipeline/SRC07NoChangeShortCircuitTest.java`, `backend/common/src/test/java/dev/emitkit/common/messaging/GenerationJobTest.java`; one added test in `backend/worker-app/src/test/java/dev/emitkit/worker/messaging/WRK11RetryCancelIT.java`

## Interfaces

- **Consumes:**
  - From [SRC-01](SRC-01-spec-sources-schema.md): `SpecSource` (`getId()`, `getKind()` as `SpecSourceKind.URL | REPO_FILE`, `getUrl()`, `getUrlAuthHeaderEnc()`), `SpecSourceKind`, `GenerationRunRepository.findLastSuccessfulNonDryRunBySpecSourceId(String)` (already defined there; this ticket adds no finder).
  - From [SRC-03](SRC-03-scope-endpoints-by-source.md): `GenerationJob(String runId, int attempt, @Nullable String specSourceId)` and the 2-argument constructor.
  - From [SRC-04](SRC-04-worker-per-source.md): `RunContext.source()` (accessor name `source`), and the REPO_FILE branch of `FetchSpecStep` as SRC-04 leaves it, with its `NOT_IMPLEMENTED` URL branch that this ticket replaces.
  - From [SRC-06](SRC-06-ssrf-safe-fetcher.md): `SafeHttpFetcher.create(boolean allowHttp)`, `fetch(URI, AuthHeader)`, `AuthHeader`, `ErrorCode.SPEC_FETCH_BLOCKED`, `ErrorCode.SPEC_FETCH_FAILED` with the `retryable` extra, `ErrorCode.SPEC_TOO_LARGE`.
  - From [SRC-02](SRC-02-spec-sources-api.md): the stored value of `url_auth_header_enc` is the **whole header line** `Name: value`, validated at write time (no CR/LF, token name), encrypted with `SecretContext("spec_sources", "url_auth_header_enc", sourceId)`.
  - `SecretCipher.decrypt(String, SecretContext)`; `SpecSnapshotRepository.findById`; `GenerationRun.getSpecSnapshotId()`, `getConfigId()`; `RunLogger.mask(String)` (adds a secret to the log redaction list); `TransientException(ErrorCode, String)`.
- **Produces:**
  - `UrlSpecFetcher` (package `dev.emitkit.worker.steps`):
    ```java
    @Component
    public class UrlSpecFetcher {
      public UrlSpecFetcher(SafeHttpFetcher fetcher, SecretCipher cipher);
      /** The spec text. Throws AppException(SPEC_FETCH_BLOCKED | SPEC_FETCH_FAILED | SPEC_TOO_LARGE). */
      public String fetch(SpecSource source);
    }
    ```
    The decrypted header is the full header line, `Name: value`, as SRC-02 writes it. Split on the first `:`, trim both sides, then build `AuthHeader(name, value)`. A stored value with no `:` or an empty name or value is `AppException(SPEC_FETCH_FAILED, "stored auth header is malformed")` with `retryable=false`. Call `log.mask(value)` on the decrypted value (and on the whole line) before the fetch, so a leak through any later log line is redacted.
  - `ContentHash.sha256Hex(String content)`: lower-case hex, the same function ParseSpecStep used.
  - **`GenerationJob` final shape. This ticket owns the `skipIfUnchanged` field; SCH-02 only sets it** (SCH-02 must depend on this ticket and drop its own component change and `withAttempt`):
    ```java
    public record GenerationJob(String runId, int attempt, @Nullable String specSourceId, boolean skipIfUnchanged) {
      public GenerationJob(String runId, int attempt) { this(runId, attempt, null, false); }
      public GenerationJob(String runId, int attempt, @Nullable String specSourceId) { this(runId, attempt, specSourceId, false); }
      public GenerationJob withAttempt(int next) { return new GenerationJob(runId, next, specSourceId, skipIfUnchanged); }
    }
    ```
    A queued message without the field (v1, in flight) reads as `skipIfUnchanged=false`. The worker reads the flag from the delivered job: `GenerationJobListener` (line ~124, `runner.run(runId)`) becomes `runner.run(runId, job.skipIfUnchanged())`; `PipelineRunner.run(String runId, boolean skipIfUnchanged)` hands it to the steps as `RunContext.skipIfUnchanged()`. The one-argument `run(runId)` stays and delegates with `false`, and `RunContext` gets a second constructor with a trailing `boolean skipIfUnchanged` while the existing constructor delegates with `false`, so every v1 test compiles unchanged. Add `GenerationJobListener.java` and `RunContext.java` to the modified files.
  - `StepResult.Done(String summary, @Nullable String specSnapshotId)`: a new permit. `PipelineRunner` finishes the run as `SUCCESS` in one transaction on the locked row (`status`, `finishedAt`, `currentStep`, and `spec_snapshot_id = specSnapshotId` when given), skips every later step, writes `summary` to the run log (`info`), calls `log.done()`, and creates no version row, no commit and no PR. It emits no `RunFinished` event: a daily "no changes" run must not notify anyone (NTF-02 must not add one for this path).
  - Short-circuit rule, fixed here. After FETCH_SPEC has the content, `FetchSpecStep` returns `Done("no changes", matchedSnapshotId)` when **all** hold:
    1. the run is not a dry run (a dry run is a preview; it always goes on);
    2. `source.getKind() == URL || ctx.skipIfUnchanged()`;
    3. `findLastSuccessfulNonDryRunBySpecSourceId(source.getId())` finds a run `L` with a snapshot, and `ContentHash.sha256Hex(content)` equals that snapshot's `contentHash`;
    4. `L.getConfigId()` equals this run's `configId`. A saved config change must regenerate even when the spec text is the same.

    `matchedSnapshotId` is `L`'s snapshot. Writing it onto the no-change run is what lets the **next** run compare against a run that has a snapshot: a `Done` run is `SUCCESS` and non-dry, so without the pointer it would be "the last successful run" with no snapshot, and every later run would regenerate. A REPO_FILE source is never short-circuited unless `skipIfUnchanged` is set. The spec's word "forced" has no implementation in v2; this ticket adds no force option and treats every non-dry run as not forced. See *Done when*.
  - FETCH_SPEC for URL sources: `FetchOutput(null, content)`, so `commit_sha` stays null. `SpecFetchConfig` builds the bean `SafeHttpFetcher.create(environment.acceptsProfiles(Profiles.of("dev")))`; the API (SRC-02) accepts `http` URLs under the same condition.

## Tasks

### Task 1: SafeHttpFetcher bean, UrlSpecFetcher and the URL branch of FetchSpecStep

- [ ] **Step 1: Write the failing test**

```java
// SRC07SpecFromUrlTest (SafeHttpFetcher and SecretCipher are fakes; RunContext is built in the test)
@Test void urlSource_fetchesWithDecryptedHeader() {
  // stored "Authorization: Bearer s3cret" decrypts with SecretContext("spec_sources","url_auth_header_enc", id)
  // fake fetcher receives URI = source url and AuthHeader("Authorization", "Bearer s3cret") and returns "openapi: 3.0.3"
  // -> StepResult.Continue(new FetchOutput(null, "openapi: 3.0.3")); log.mask called with "Bearer s3cret"
}
@Test void urlSource_noAuthHeader_sendsNull() { /* urlAuthHeaderEnc == null -> fetcher gets null auth */ }
@Test void urlSource_commitShaStaysNull() { /* FetchOutput.commitSha() == null; run.getCommitSha() stays null; vcs never called */ }
@Test void urlSource_blocked_failsWithoutRetry() {
  // fetcher throws AppException(SPEC_FETCH_BLOCKED, "host resolves to a blocked address")
  // -> StepResult.Fail(SPEC_FETCH_BLOCKED, msg), not TransientException; msg contains the host "example.com"
}
@Test void urlSource_fetchFailed_retryableTrue_throwsTransient() {
  // AppException(SPEC_FETCH_FAILED, extra {"retryable": true}) -> TransientException(SPEC_FETCH_FAILED) (RetryRouter retries it)
}
@Test void urlSource_fetchFailed_retryableFalse_failsRun() { /* 404 / "host not found" -> StepResult.Fail(SPEC_FETCH_FAILED, msg) */ }
@Test void urlSource_tooLarge_failsSpecTooLarge() { /* SPEC_TOO_LARGE -> Fail(SPEC_TOO_LARGE, ...) */ }
@Test void failureMessage_hasHostOnly_neverQueryOrHeader() {
  // url "https://example.com/s.yaml?token=q1", header "Authorization: Bearer s3cret", fetcher fails
  // -> Fail message contains "example.com", not "q1", not "s3cret", not "/s.yaml"
}
@Test void malformedStoredHeader_failsSpecFetchFailed() { /* stored "NoColonHere" -> Fail(SPEC_FETCH_FAILED, "stored auth header is malformed"), fetcher never called */ }
@Test void repoFileSource_unchangedBehaviour() { /* REPO_FILE path still calls vcs.getFile; SafeHttpFetcher never called */ }
@Test void parseSpec_nullCommitSha_storesFetchOutputWithoutNpe() {
  // FetchOutput(null, content) through ParseSpecStep: snapshot saved, FETCH_SPEC output becomes {"commitSha":null}; no NullPointerException
}
@Test void specFetchConfig_allowHttpOnlyUnderDevProfile() { /* ApplicationContextRunner: profile dev -> http URL allowed by the bean; no profile -> BLOCKED */ }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run (from `backend/`): `./gradlew :worker-app:test --tests '*SRC07SpecFromUrlTest*'`

- [ ] **Step 3: Implement**

- `ContentHash`: move `sha256Hex` out of `ParseSpecStep` unchanged. `ParseSpecStep` calls `ContentHash.sha256Hex(content)` and replaces both `Map.of("commitSha", commitSha)` with `new FetchOutput(commitSha, null)`. Its tests must still pass as they are.
- `SpecFetchConfig`: `@Configuration(proxyBeanMethods = false)`, `@Bean SafeHttpFetcher safeHttpFetcher(Environment env) { return SafeHttpFetcher.create(env.acceptsProfiles(Profiles.of("dev"))); }`.
- `UrlSpecFetcher`: `fetch(source, log)` decrypts `source.getUrlAuthHeaderEnc()` when it is not null, parses it as described above, calls `log.mask` on the secret, then `fetcher.fetch(URI.create(source.getUrl()), auth)`. The decrypted value is never logged or put in a message.
- `FetchSpecStep.execute`: if `ctx.source().getKind() == URL`, log `Fetching spec from <host>` (`ctx.log().info`) and call `urlFetcher.fetch(...)`. On `AppException e`: `SPEC_FETCH_FAILED` with `e.extra().get("retryable") == Boolean.TRUE` throws `new TransientException(e.code(), msg)`; every other code returns `StepResult.Fail(e.code(), msg)`. `msg` is `"spec fetch failed (" + code + ") for host " + host + ": " + e.getMessage()`, where `host` is `URI.create(source.getUrl()).getHost()`. Never include the path, the query or any header (`PipelineRunner` writes `Fail.message()` to the run log, which is the clear log line). On success return `Continue(new FetchOutput(null, content))`. Replace the SRC-04 `NOT_IMPLEMENTED` branch; the REPO_FILE branch keeps its code. No flag check here.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :worker-app:test --tests '*SRC07SpecFromUrlTest*'` and `./gradlew :worker-app:test --tests '*WRK03*'`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): fetch URL spec sources through the SSRF-safe fetcher"`

### Task 2: skipIfUnchanged on the job, Done result and the no-change short-circuit

- [ ] **Step 1: Write the failing test**

```java
// GenerationJobTest (common)
@Test void twoArgConstructor_equalsFourArgWithNullAndFalse() { assertThat(new GenerationJob("R", 1)).isEqualTo(new GenerationJob("R", 1, null, false)); }
@Test void jsonWithoutNewFields_readsAsNullSourceAndFalse() { /* {"runId":"R","attempt":1} -> specSourceId null, skipIfUnchanged false (the v1 in-flight message) */ }
@Test void json_roundTripsSkipIfUnchanged() { }
@Test void withAttempt_keepsSourceAndFlag() { assertThat(new GenerationJob("R", 0, "S", true).withAttempt(2)).isEqualTo(new GenerationJob("R", 2, "S", true)); }

// WRK11RetryCancelIT (one new test, copy transientFailure_retriesWithNextAttempt)
@Test void retriedJob_keepsSpecSourceIdAndSkipIfUnchanged() { /* publish GenerationJob(runId,0,"S",true); step throws TransientException once; the job on the retry queue is (runId,1,"S",true) */ }

// SRC07NoChangeShortCircuitTest (in-memory repos; fake steps after FETCH_SPEC)
@Test void unchangedHash_urlSource_finishesSuccessNoChanges() {
  // last SUCCESS non-dry-run run L of the source has snapshot hash H and the same configId; fetched content hashes to H
  // -> run status SUCCESS, finishedAt set, run log has "no changes", PARSE_SPEC and later steps never invoked,
  //    no sdk_versions row, no commit_sha, no pr_url; run.spec_snapshot_id == L's snapshot id
}
@Test void unchangedHash_skipIfUnchangedJob_repoFileSource_finishesSuccessNoChanges() { /* REPO_FILE, ctx.skipIfUnchanged=true -> Done */ }
@Test void unchangedHash_repoFileSource_notSkipIfUnchanged_continues() { /* REPO_FILE, flag false -> Continue; v1 flow */ }
@Test void changedHash_continues() { }
@Test void noPriorSuccess_continues() { }
@Test void dryRun_neverShortCircuits() { /* urlSource, dry_run=true, hash unchanged -> Continue */ }
@Test void lastRunWasDryRun_ignoredForComparison() { /* latest run is a dry_run SUCCESS with hash H; last non-dry-run SUCCESS has G; fetched H -> Continue */ }
@Test void failedPriorRun_ignoredForComparison() { /* latest run FAILED with hash H; last SUCCESS has G; fetched H -> Continue */ }
@Test void configChangedSinceLastSuccess_continues() { /* same hash, L.configId != run.configId -> Continue (regenerate) */ }
@Test void secondUnchangedRunAfterDone_stillShortCircuits() {
  // run 1 SUCCESS with snapshot S (hash H); run 2 Done (gets spec_snapshot_id S); run 3 same content -> Done again
  // (proves the Done run carries the snapshot pointer, so the chain does not break)
}
@Test void doneAfterCancelRequested_doesNotOverwriteTerminalStatus() { /* run already CANCELLED when Done arrives -> update() returns empty, status stays CANCELLED */ }
@Test void doneResult_doesNotEmitRunFinished() { /* no outbox/event bean is called on the Done path */ }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :common:test --tests '*GenerationJobTest*' :worker-app:test --tests '*SRC07NoChange*'`

- [ ] **Step 3: Implement**

- `GenerationJob`: the record in *Produces*. `RetryRouter.retry`: `rabbit.convertAndSend("", Queues.retryQueueFor(next), job.withAttempt(next))`. `GenerationJobListener` passes `job.skipIfUnchanged()` to `runner.run`. `PipelineRunner.run(runId, skipIfUnchanged)` builds `RunContext` through the new constructor.
- `StepResult`: `record Done(String summary, @Nullable String specSnapshotId) implements StepResult {}`.
- `FetchSpecStep`: after the content is read (both kinds), apply the four-point rule from *Produces* (load `L`, then `snapshots.findById(L.getSpecSnapshotId())`, compare `getContentHash()`); when it holds return `new StepResult.Done("no changes", snapshot.getId())`. The REPO_FILE branch has already recorded `commit_sha` by then; leave it (the commit it read is true). Do not save a FETCH_SPEC output on this path.
- `PipelineRunner`: add `case StepResult.Done d ->`: `update(runId, r -> { r.setStatus(SUCCESS); r.setFinishedAt(clock.instant()); if (d.specSnapshotId() != null) r.setSpecSnapshotId(d.specSnapshotId()); })`; when it returns present, `log.info(d.summary())` then `log.done()`; then `return` (the existing `finally` closes the logger). A terminal run is not written (existing `update` rule). Match on the sealed interface in any other `switch` over `StepResult` (compile will list them: grep `case StepResult.Park`).

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :common:test --tests '*GenerationJobTest*' :worker-app:test --tests '*SRC07*' --tests '*WRK11*'` and then `./gradlew :worker-app:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): end unchanged spec runs as SUCCESS with no changes"`

---

## Done when

- [ ] All tasks above are committed on `ticket/src-07`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] A golden test shows a REPO_FILE run with `skipIfUnchanged=false` produces the same output as before this ticket.
- [ ] Creating or editing a URL source needs `SPEC_URL` (SRC-02). The worker does not check the flag, so a URL source created earlier keeps running after the flag is turned off (state this in the PR).
- [ ] PR description lists what this ticket **Produces**: `UrlSpecFetcher`, `ContentHash`, `SpecFetchConfig`, the final `GenerationJob` shape with `skipIfUnchanged` and `withAttempt`, `StepResult.Done`, `RunContext.skipIfUnchanged()`.
- [ ] PR description notes: (1) SCH-02 only sets `skipIfUnchanged` and depends on this ticket; (2) "forced" runs are not defined in the spec: every non-dry run counts as not forced, so a manual run on an unchanged URL source ends with "no changes", but a dry run, or a run after a config change, goes on; (3) a "no changes" run emits no `RunFinished` event.
