# RUN-06 · Run model v2 + VcsClient comments, statuses, PR files

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Give generation runs the v2 trigger values, a source ref and a preview PR number, and give `VcsClient` the comment, commit-status and PR-file calls that the schedule and PR preview tickets need.

**Lane:** API · **Depends on:** — · **Size budget:** ~650 changed lines (hard limit 1000) · **Branch:** `ticket/run-06`

**Spec:** v2 §5.0 · **Flag:** none. The new trigger values and columns are inert until SCH-02 and PRV-01 write them, and those tickets are flag-gated.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/domain/src/main/resources/db/migration/V10__run_model_v2.sql`
- Modify: `backend/domain/src/main/java/dev/emitkit/domain/RunTrigger.java` (adds `SCHEDULE`, `PR_PREVIEW`)
- Modify: `backend/domain/src/main/java/dev/emitkit/domain/GenerationRun.java` (adds `sourceRef`, `previewPrNumber` with getters and setters)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/runs/RunSummary.java` (adds `sourceRef`, `previewPrNumber`)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/runs/RunDetail.java` (adds `sourceRef`, `previewPrNumber`)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/runs/RunMapper.java` (fills the new fields)
- Create: `backend/vcs/src/main/java/dev/emitkit/vcs/IssueComment.java` (record `IssueComment(long id, String body, String author)`)
- Create: `backend/vcs/src/main/java/dev/emitkit/vcs/CommitState.java` (enum `PENDING, SUCCESS, FAILURE, ERROR`)
- Create: `backend/vcs/src/main/java/dev/emitkit/vcs/PullRequestFile.java` (record `PullRequestFile(String path, String status)`)
- Modify: `backend/vcs/src/main/java/dev/emitkit/vcs/VcsClient.java` (four new methods)
- Modify: `backend/vcs/src/main/java/dev/emitkit/vcs/github/GitHubVcsClient.java`
- Modify: `backend/vcs/src/main/java/dev/emitkit/vcs/ratelimit/RateLimitedVcsClient.java`
- Modify: `backend/vcs/src/testFixtures/java/dev/emitkit/vcs/fake/InMemoryVcsClient.java`
- Modify: `frontend/openapi.json` and `frontend/src/lib/api/generated/schema.d.ts` (regenerated, `scripts/export-openapi.sh`)
- Test: `backend/domain/src/test/java/dev/emitkit/domain/GenerationRunV2IT.java`
- Test: `backend/vcs/src/test/java/dev/emitkit/vcs/github/GitHubVcsClientCommentsTest.java`
- Test: `backend/vcs/src/test/java/dev/emitkit/vcs/fake/InMemoryVcsClientTest.java` (extend)
- Test: `backend/vcs/src/test/java/dev/emitkit/vcs/ratelimit/RateLimitedVcsClientTest.java` (extend)

## Interfaces

- **Consumes:** existing `GenerationRun`, `GenerationRunRepository`, `RunMapper`, `GitHubVcsClient` (uses the same GitHub API client it already uses for `comment` and `createTag`), `RateLimitedVcsClient`, `InMemoryVcsClient`.
- **Produces:**
  - **Migration `V10__run_model_v2.sql`**:
    ```sql
    ALTER TABLE generation_runs DROP CONSTRAINT generation_runs_trigger_check;
    ALTER TABLE generation_runs ADD CONSTRAINT generation_runs_trigger_check
        CHECK (trigger IN ('MANUAL', 'WEBHOOK', 'RERUN', 'SCHEDULE', 'PR_PREVIEW'));
    ALTER TABLE generation_runs ADD COLUMN source_ref varchar(64);
    ALTER TABLE generation_runs ADD COLUMN preview_pr_number integer;
    ```
    Both new columns are nullable with no default. Existing rows keep their values.
  - **Java enum** `dev.emitkit.domain.RunTrigger`: `MANUAL, WEBHOOK, RERUN, SCHEDULE, PR_PREVIEW`. Stored by name.
  - **Entity** `GenerationRun`: `@Column(name = "source_ref", length = 64) String sourceRef` (the commit sha the spec was fetched at; null before the fetch) and `@Column(name = "preview_pr_number") Integer previewPrNumber` (null unless `trigger = PR_PREVIEW`). Getters, and setters `setSourceRef(String)`, `setPreviewPrNumber(Integer)`.
  - **API** `RunSummary` and `RunDetail` gain, as the last components:
    `@Nullable String sourceRef` (JSON `sourceRef`, string or null) and `@Nullable Integer previewPrNumber` (JSON `previewPrNumber`, integer or null). `trigger` already exists; its JSON values are now the five names above.
  - **VCS records** (package `dev.emitkit.vcs`):
    - `record IssueComment(long id, String body, String author)`
    - `enum CommitState { PENDING, SUCCESS, FAILURE, ERROR }`
    - `record PullRequestFile(String path, String status)`. `status` is GitHub's value: `added`, `modified`, `removed`, `renamed`.
  - **`VcsClient` additions**:
    ```java
    /** Comments on the pull request, oldest first. */
    List<IssueComment> listComments(String repo, int prNumber);
    /** Replaces the body of comment {@code commentId}. Fails with not-found if it does not exist. */
    void updateComment(String repo, long commentId, String body);
    /** Sets the commit status {@code context} on {@code sha}. {@code targetUrl} may be null. */
    void setCommitStatus(String repo, String sha, String context, CommitState state, String description, @Nullable String targetUrl);
    /** Files changed by the pull request, across all pages. */
    List<PullRequestFile> listPullRequestFiles(String repo, int prNumber);
    ```
  - `InMemoryVcsClient` (test fixture) stores comments and commit statuses in memory. Its `commitStatuses(String repo, String sha)` accessor returns the recorded `CommitState` list, in call order. `setPullRequestFiles(repo, prNumber, List<PullRequestFile>)` seeds files.
  - Any other class that `implements VcsClient` must also implement the four methods. Find them with `grep -rn "implements VcsClient" backend`.

## Tasks

### Task 1: Run columns and trigger values

- [ ] **Step 1: Write the failing test**

`backend/domain/src/test/java/dev/emitkit/domain/GenerationRunV2IT.java` (Testcontainers Postgres, real migrations):

```java
@Test void scheduleTrigger_persistsAndReadsBack() { }        // save run with RunTrigger.SCHEDULE; reload; trigger == SCHEDULE
@Test void prPreviewTrigger_persistsAndReadsBack() { }       // RunTrigger.PR_PREVIEW
@Test void unknownTriggerName_rejectedByCheck() { }          // native INSERT with trigger 'CRON' throws DataIntegrityViolationException
@Test void sourceRefAndPreviewPr_defaultNull() { }           // new run: getSourceRef() == null, getPreviewPrNumber() == null
@Test void sourceRefAndPreviewPr_persistWhenSet() { }        // setSourceRef("a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6e7f8a9b0"), setPreviewPrNumber(42): reload equal
```

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :domain:test --tests 'dev.emitkit.domain.GenerationRunV2IT'`

- [ ] **Step 3: Implement**

1. `V10__run_model_v2.sql`: the SQL in Interfaces.
2. `RunTrigger`: add `SCHEDULE` and `PR_PREVIEW` after `RERUN`. Keep the Javadoc.
3. `GenerationRun`: add the two fields and accessors next to `commitSha` and `sdkVersion`.
4. `RunSummary` and `RunDetail`: add the two components last, `@Schema(requiredMode = REQUIRED, types = {"string","null"})` for `sourceRef` and `@Schema(requiredMode = REQUIRED, types = {"integer","null"})` for `previewPrNumber`, same style as `sdkVersion` and `prNumber` in `RunSummary`.
5. `RunMapper`: map both fields in the summary and detail builders.
6. Constructors that call `new RunSummary(...)` or `new RunDetail(...)` in main and test code: pass the two values. `grep -rn "new RunSummary(\|new RunDetail(" backend`.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :domain:test --tests 'dev.emitkit.domain.GenerationRunV2IT' :api-app:test --tests '*RunMapper*' --tests '*RunController*'`

- [ ] **Step 5: Commit**: `git commit -m "feat(domain): run model v2 trigger values, source ref and preview PR number"`

### Task 2: VcsClient comments, commit statuses and PR files

- [ ] **Step 1: Write the failing test**

`backend/vcs/src/test/java/dev/emitkit/vcs/fake/InMemoryVcsClientTest.java` (extend) and `backend/vcs/src/test/java/dev/emitkit/vcs/github/GitHubVcsClientCommentsTest.java` (WireMock-backed, same style as `GitHubVcsClientFilesTest`):

```java
@Test void listComments_returnsIdBodyAuthorOldestFirst() { }   // 2 comments, ids 11 and 12: [IssueComment(11,...), IssueComment(12,...)]
@Test void updateComment_changesBody() { }                      // updateComment("o/r", 11, "new"): listComments shows "new" for id 11
@Test void updateComment_missing_throwsNotFound() { }           // comment id 999 -> VcsNotFoundException (existing vcs error type)
@Test void setCommitStatus_postsContextStateAndDescription() { }  // state SUCCESS, context "emitkit/preview": POST /repos/o/r/statuses/{sha} body {"state":"success","context":"emitkit/preview","description":"d","target_url":"u"}
@Test void setCommitStatus_nullTargetUrl_omitsField() { }       // body has no target_url
@Test void listPullRequestFiles_returnsAllPages() { }           // page 1 has 100 files, page 2 has 1: 101 PullRequestFile entries
@Test void inMemory_commitStatuses_recordedInCallOrder() { }    // PENDING then SUCCESS on the same sha -> [PENDING, SUCCESS]
@Test void rateLimited_commentCallsCountAgainstQuota() { }      // RateLimitedVcsClientTest: each of the four methods takes one permit
```

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :vcs:test --tests '*GitHubVcsClientCommentsTest' --tests '*InMemoryVcsClientTest' --tests '*RateLimitedVcsClientTest'`

- [ ] **Step 3: Implement**

1. Add the three records and the enum in `dev.emitkit.vcs`. Each gets a one-line Javadoc.
2. Add the four methods to `VcsClient` with the Javadoc in Interfaces.
3. `GitHubVcsClient`: implement each method in the same style as `comment` (wrap `IOException | GHException` with `GitHubErrors.map`). `listComments` reads the issue's comments in order. `updateComment` finds the comment by id and updates its body. `setCommitStatus` calls the repository's commit-status API with the `GHCommitState` that matches `CommitState` (`PENDING`→pending, `SUCCESS`→success, `FAILURE`→failure, `ERROR`→error). `listPullRequestFiles` reads the PR's file list, which GitHub pages.
4. `RateLimitedVcsClient`: each new method acquires one permit from the existing limiter before it delegates, the same as its neighbours.
5. `InMemoryVcsClient`: a `Map<String, List<IssueComment>>` keyed by `repo#pr`, a `Map<String, List<CommitState>>` keyed by `repo@sha`, and a `Map<String, List<PullRequestFile>>` keyed by `repo#pr`. `updateComment` on an unknown id throws the same not-found exception the other fake methods throw.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :vcs:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(vcs): comments, commit statuses and PR files on VcsClient"`

### Task 3: OpenAPI contract for the run fields

- [ ] **Step 1: Write the failing test**

Extend the existing OpenAPI snapshot test so it expects `RunSummary` and `RunDetail` to have `sourceRef` and `previewPrNumber`, and `RunTrigger` to list `SCHEDULE` and `PR_PREVIEW`.

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :api-app:test --tests '*OpenApiSnapshotTest'`

- [ ] **Step 3: Implement**

Run `scripts/export-openapi.sh`. Commit the regenerated `frontend/openapi.json` and `frontend/src/lib/api/generated/schema.d.ts`. Run `cd frontend && pnpm tsc --noEmit` and fix any literal `RunSummary` or `RunDetail` objects in test fixtures (`grep -rln "trigger: \"" frontend/src`) by adding `sourceRef: null, previewPrNumber: null`.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :api-app:test --tests '*OpenApiSnapshotTest'` and `cd frontend && pnpm vitest run src/features/runs src/features/run`

- [ ] **Step 5: Commit**: `git commit -m "chore(api): regenerate OpenAPI and client for run model v2"`

---

## Done when

- [ ] All tasks above are committed on `ticket/run-06`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. Existing run and webhook tests pass with the new trigger values.
- [ ] Existing rows are unchanged: their `trigger` values still pass the new CHECK, and the new columns read as null.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start: the `RunTrigger` values, the two entity fields and setters, the `VcsClient` methods with their signatures, and `CommitState`.
