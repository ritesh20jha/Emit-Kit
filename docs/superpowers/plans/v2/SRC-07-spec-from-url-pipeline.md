# SRC-07 · Spec from URL in the pipeline + no-change short-circuit

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The worker fetches a `kind=URL` spec through the SSRF-safe fetcher, and ends a run as `SUCCESS` with "no changes" when the content matches the source's last successful snapshot.

**Lane:** WRK · **Depends on:** [SRC-04](SRC-04-worker-per-source.md), [SRC-06](SRC-06-ssrf-safe-fetcher.md) · **Size budget:** ~550 changed lines (hard limit 1000) · **Branch:** `ticket/src-07`

**Spec:** v2 §3 (Spec from URL), §5.1 (`skip_if_unchanged`) · **Flag:** `SPEC_URL` (URL path only; the REPO_FILE path is unchanged)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/UrlSpecFetcher.java`, `backend/worker-app/src/main/java/dev/emitkit/worker/steps/ContentHash.java`
- Modify:
  - `backend/worker-app/src/main/java/dev/emitkit/worker/steps/FetchSpecStep.java` (branch on `RunContext.specSource().kind()`)
  - `backend/worker-app/src/main/java/dev/emitkit/worker/steps/FetchOutput.java` (`commitSha` becomes `@Nullable`)
  - `backend/worker-app/src/main/java/dev/emitkit/worker/steps/ParseSpecStep.java` (use `ContentHash.sha256Hex`; the private copy moves)
  - `backend/worker-app/src/main/java/dev/emitkit/worker/pipeline/StepResult.java` (add `Done`)
  - `backend/worker-app/src/main/java/dev/emitkit/worker/pipeline/PipelineRunner.java` (handle `Done`)
  - `backend/common/src/main/java/dev/emitkit/common/messaging/GenerationJob.java` (add `skipIfUnchanged`)
  - `backend/domain/src/main/java/dev/emitkit/domain/GenerationRunRepository.java` (add one finder)
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/steps/SRC07SpecFromUrlTest.java`, `backend/worker-app/src/test/java/dev/emitkit/worker/pipeline/SRC07NoChangeShortCircuitTest.java`

## Interfaces

- **Consumes:**
  - From [SRC-01](SRC-01-spec-sources-schema.md): `SpecSource` (`getId()`, `kind()` as `SpecSourceKind.URL | REPO_FILE`, `getUrl()`, `getUrlAuthHeaderEnc()`), `SpecSourceKind`.
  - From [SRC-04](SRC-04-worker-per-source.md): `RunContext.specSource()`, and the REPO_FILE branch of `FetchSpecStep` as SRC-04 leaves it.
  - From [SRC-06](SRC-06-ssrf-safe-fetcher.md): `SafeHttpFetcher.create(boolean allowHttp)`, `fetch(URI, AuthHeader)`, `AuthHeader`, `ErrorCode.SPEC_FETCH_BLOCKED`, `ErrorCode.SPEC_FETCH_FAILED`.
  - `SecretCipher.decrypt(String, SecretContext)`, `SecretContext("spec_sources", "url_auth_header_enc", sourceId)`.
  - `SpecSnapshotRepository.findById`, and `GenerationRun.getSpecSnapshotId()`.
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
    The decrypted header is stored as the full header line, `Name: value`, as SRC-02 writes it. Split on the first `:`, trim both sides, then build `AuthHeader(name, value)`. A stored value with no `:` is `SPEC_FETCH_FAILED("stored auth header is malformed")`.
  - `ContentHash.sha256Hex(String content)`: lower-case hex, the same function ParseSpecStep used.
  - `GenerationJob(String runId, int attempt, boolean skipIfUnchanged)`, with a constructor `GenerationJob(String runId, int attempt)` that sets `skipIfUnchanged=false`. SCH-02 sets the flag to true for schedule runs.
  - `StepResult.Done(String summary)`: a new permit. `PipelineRunner` finishes the run as `SUCCESS`, skips every later step, writes `summary` to the run log, and creates no version row.
  - `GenerationRunRepository.findFirstBySpecSourceIdAndStatusAndDryRunFalseOrderByCreatedAtDescIdDesc(String specSourceId, RunStatus status)` returning `Optional<GenerationRun>`.
  - Short-circuit rule, fixed here: the run ends `Done("no changes")` after FETCH_SPEC when **both** hold:
    1. the sha-256 of the fetched content equals `contentHash` of the snapshot the source's last `SUCCESS`, non-dry-run run used (`generation_runs.spec_snapshot_id`), and
    2. `source.kind == URL || job.skipIfUnchanged`.

    No run is ever short-circuited on a REPO_FILE source unless `skipIfUnchanged` is set. The spec's word "forced" has no implementation in v2 yet. This ticket adds no force option. See the report note in *Done when*.
  - FETCH_SPEC for URL sources: `FetchOutput(null, content)`, so `commit_sha` stays null.

## Tasks

### Task 1: UrlSpecFetcher and the URL branch of FetchSpecStep

- [ ] **Step 1: Write the failing test**

```java
// SRC07SpecFromUrlTest (SafeHttpFetcher and SecretCipher are fakes; RunContext is built in the test)
@Test void urlSource_fetchesWithDecryptedHeader() {
  // stored "Authorization: Bearer s3cret" decrypts with SecretContext("spec_sources","url_auth_header_enc", id)
  // fake fetcher receives AuthHeader("Authorization", "Bearer s3cret") and returns "openapi: 3.0.3"
  // -> StepResult.Continue(new FetchOutput(null, "openapi: 3.0.3"))
}
@Test void urlSource_noAuthHeader_sendsNull() { /* urlAuthHeaderEnc == null -> fetcher gets null auth */ }
@Test void urlSource_commitShaStaysNull() { /* FetchOutput.commitSha() == null; run.getCommitSha() stays null */ }
@Test void urlSource_blocked_failsWithoutRetry() {
  // fetcher throws AppException(SPEC_FETCH_BLOCKED, "host resolves to a blocked address")
  // -> StepResult.Fail(SPEC_FETCH_BLOCKED, ...), not TransientException
}
@Test void urlSource_fetchFailed_failsWithLogLine() {
  // AppException(SPEC_FETCH_FAILED) -> Fail(SPEC_FETCH_FAILED, ...); RunLogger got one line naming the code and the host (no path query, no header)
}
@Test void urlSource_tooLarge_failsSpecTooLarge() { /* SPEC_TOO_LARGE -> Fail(SPEC_TOO_LARGE, ...) */ }
@Test void malformedStoredHeader_failsSpecFetchFailed() { /* stored "NoColonHere" -> Fail(SPEC_FETCH_FAILED, "stored auth header is malformed") */ }
@Test void repoFileSource_unchangedBehaviour() { /* REPO_FILE path still calls vcs.getFile; SafeHttpFetcher never called */ }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run (from `backend/`): `./gradlew :worker-app:test --tests '*SRC07SpecFromUrlTest*'`

- [ ] **Step 3: Implement**

- `ContentHash`: move `sha256Hex` out of `ParseSpecStep` unchanged. `ParseSpecStep` calls `ContentHash.sha256Hex(content)`. Its tests must still pass as they are.
- `UrlSpecFetcher`: `fetch(source)` does the following. It decrypts `source.getUrlAuthHeaderEnc()` with `cipher.decrypt(enc, new SecretContext("spec_sources", "url_auth_header_enc", source.getId()))` when the column is not null. It parses the header as described above. Then it calls `fetcher.fetch(URI.create(source.getUrl()), auth)`. The decrypted value must not be logged.
- `FetchSpecStep.execute`: if `ctx.specSource().kind() == URL`, call `urlFetcher.fetch(source)` and map errors to `StepResult.Fail(e.code(), <message>)`. Log one line through `ctx.log()` in the form `spec fetch failed: <code> host=<host>`. Use the host only. Return `Continue(new FetchOutput(null, content))`. The REPO_FILE branch keeps its SRC-04 code.
- Add `@ConditionalOnProperty` to nothing new. `UrlSpecFetcher` is a plain `@Component`, and the flag check happens at the API (URL source creation needs `SPEC_URL`). Keep the worker branch free of flag checks.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :worker-app:test --tests '*SRC07SpecFromUrlTest*'`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): fetch URL spec sources through the SSRF-safe fetcher"`

### Task 2: No-change short-circuit

- [ ] **Step 1: Write the failing test**

```java
// SRC07NoChangeShortCircuitTest (in-memory repos; fake PipelineRunner harness)
@Test void unchangedHash_urlSource_finishesSuccessNoChanges() {
  // last SUCCESS non-dry-run run for the source has snapshot hash H; fetched content hashes to H
  // -> run status SUCCESS, log line "no changes", later steps never invoked (PARSE_SPEC, COMMIT_OUTPUT, PR)
}
@Test void unchangedHash_skipIfUnchangedJob_repoFileSource_finishesSuccessNoChanges() {
  // REPO_FILE source, job.skipIfUnchanged=true, hash H unchanged -> Done("no changes")
}
@Test void unchangedHash_repoFileSource_notSkipIfUnchanged_continues() {
  // REPO_FILE source, job.skipIfUnchanged=false, hash H unchanged -> Continue; the v1 flow runs
}
@Test void changedHash_continues() { /* hash differs -> Continue */ }
@Test void noPriorSuccess_continues() { /* first run for the source -> Continue */ }
@Test void lastRunWasDryRun_ignoredForComparison() { /* latest run is a dry_run SUCCESS with hash H; last non-dry-run SUCCESS has hash G; fetched H -> Continue */ }
@Test void failedPriorRun_ignoredForComparison() { /* latest run FAILED with snapshot hash H; last SUCCESS has G; fetched H -> Continue */ }
@Test void doneResult_skipsLaterStepsAndWritesNoVersion() { /* PipelineRunner: Done -> run SUCCESS, no sdk_versions row, no commit */ }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :worker-app:test --tests '*SRC07NoChangeShortCircuitTest*'`

- [ ] **Step 3: Implement**

- `GenerationJob`: add the `skipIfUnchanged` component and the two-argument constructor. Existing call sites keep compiling.
- `FetchSpecStep`: after the content is read and before `Continue`, compute `ContentHash.sha256Hex(content)`. Load the last successful run with the new finder. If the run's `specSnapshotId` is set, load that snapshot and compare `getContentHash()`. When the hash matches and the rule in *Produces* holds, return `new StepResult.Done("no changes")`.
- `StepResult`: add `record Done(String summary) implements StepResult {}`.
- `PipelineRunner`: add a `case StepResult.Done d ->` branch next to the `Continue`, `Park` and `Fail` branches. It sets the run to `SUCCESS`, writes `d.summary()` to the run log, and stops the step loop. It writes no `sdk_versions` row. Use the same transaction pattern as the existing terminal writes.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :worker-app:test --tests '*SRC07NoChangeShortCircuitTest*'` and then `./gradlew :worker-app:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): end unchanged spec runs as SUCCESS with no changes"`

---

## Done when

- [ ] All tasks above are committed on `ticket/src-07`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] A golden test shows a REPO_FILE run with `skipIfUnchanged=false` produces the same output as before this ticket.
- [ ] Off by default behind `SPEC_URL`: URL sources cannot be created without it (SRC-02), so the worker never sees a URL source with the flag off.
- [ ] PR description lists what this ticket **Produces**: `UrlSpecFetcher`, `ContentHash`, `GenerationJob.skipIfUnchanged`, `StepResult.Done`, and the new finder.
- [ ] PR description notes the open spec question: "forced" runs are not defined. This ticket treats every run as not forced. A manual run on an unchanged URL source therefore ends with "no changes".
