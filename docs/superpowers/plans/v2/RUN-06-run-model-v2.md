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
- Modify: `frontend/src/features/project-overview/format.ts` (`TRIGGER_LABEL` is a `Record<RunTrigger, string>`, so the two new values must be added or `tsc` fails: `SCHEDULE: "Schedule"`, `PR_PREVIEW: "PR preview"`)
- Modify (fixtures that build `RunSummary` / `RunDetail` objects; add `sourceRef: null, previewPrNumber: null`): `frontend/src/test/msw/handlers/projects.ts`, `frontend/src/features/run/run.test.tsx`, `frontend/src/features/project-overview/overview.test.tsx`; `pnpm tsc --noEmit` lists any other
- Test: `backend/domain/src/test/java/dev/emitkit/domain/GenerationRunV2IT.java`
- Test: `backend/vcs/src/test/java/dev/emitkit/vcs/github/GitHubVcsClientCommentsTest.java`
- Test: `backend/vcs/src/test/java/dev/emitkit/vcs/fake/InMemoryVcsClientTest.java` (extend; `fake.comments(repo, pr)` keeps returning bodies, so its existing assertion and `WRK09CommitOutputTest` / `WRK12PipelineE2EIT` keep passing)
- Test: `backend/vcs/src/test/java/dev/emitkit/vcs/ratelimit/RateLimitedVcsClientTest.java` (extend `everyMethodExceptRateLimit_isGuarded` with the four new calls)

## Interfaces

- **Consumes:** existing `GenerationRun`, `GenerationRunRepository`, `RunMapper`, `GitHubVcsClient` (package-private, built on kohsuke `org.kohsuke.github.GitHub` 1.330 as `comment` and `createTag` are), `RateLimitedVcsClient`, `InMemoryVcsClient`.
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
    /** Replaces the body of comment {@code commentId} on pull request {@code prNumber}. Fails with not-found if the PR has no such comment. */
    void updateComment(String repo, int prNumber, long commentId, String body);
    /** Sets the commit status {@code context} on {@code sha}. {@code targetUrl} may be null. */
    void setCommitStatus(String repo, String sha, String context, CommitState state, String description, @Nullable String targetUrl);
    /** Files changed by the pull request, across all pages. */
    List<PullRequestFile> listPullRequestFiles(String repo, int prNumber);
    ```
  - **`updateComment` takes the PR number** (the brief's draft was `updateComment(repo, commentId, body)`). kohsuke 1.330 can only update a `GHIssueComment` it got from `GHIssue.getComments()`: it has no get-comment-by-id call, and its raw request builder is package-private. The caller (PRV-02 `PreviewReporter`) always knows the PR number, because it has just listed that PR's comments.
  - `InMemoryVcsClient` (test fixture): `public static final String LOGIN = "emitkit-bot"`, the author of every comment made through `comment(...)` (PRV-02 only reads it). Comments move from `Map<Integer, List<String>>` to `Map<Integer, List<IssueComment>>` with ids from a counter starting at 1. `comments(repo, prNumber)` still returns the bodies. `addComment(String repo, int prNumber, String author, String body)` seeds a comment written by someone else (same PR-exists check, next id, no call recorded), so PRV-02 can prove it updates only EmitKit's own comment. `commitStatuses(String repo, String sha)` returns the recorded `CommitState` list in call order. `setPullRequestFiles(repo, prNumber, List<PullRequestFile>)` seeds files; `listPullRequestFiles` on an unseeded PR returns an empty list. Each new method records a call (`recordCall("listComments" | "updateComment" | "setCommitStatus" | "listPullRequestFiles", repo)`), so `failNext(method, ...)` and `calls(method)` work on them.
  - **Frontend:** `TRIGGER_LABEL` in `frontend/src/features/project-overview/format.ts` gains `SCHEDULE: "Schedule"` and `PR_PREVIEW: "PR preview"`.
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

Run: `cd backend && ./gradlew :domain:test --tests 'dev.emitkit.domain.GenerationRunV2IT' :api-app:test --tests '*RunMapperStepsTest' --tests '*RUN01RunsIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(domain): run model v2 trigger values, source ref and preview PR number"`

### Task 2: VcsClient comments, commit statuses and PR files

- [ ] **Step 1: Write the failing test**

`backend/vcs/src/test/java/dev/emitkit/vcs/fake/InMemoryVcsClientTest.java` (extend) and `backend/vcs/src/test/java/dev/emitkit/vcs/github/GitHubVcsClientCommentsTest.java` (WireMock-backed, same set-up as `GitHubVcsClientFilesTest`: `@WireMockTest`, stubs for `/user` and `/repos/acme/api`, `provider(wm, null).forUser("token")`; add stubs for `GET /repos/acme/api/issues/7`, `.../issues/7/comments`, `PATCH .../issues/comments/11`, `GET .../pulls/7` and `.../pulls/7/files`):

```java
@Test void listComments_returnsIdBodyAuthorOldestFirst() { }   // 2 comments, ids 11 and 12: [IssueComment(11,...), IssueComment(12,...)]
@Test void updateComment_changesBody() { }                      // updateComment("acme/api", 7, 11, "new"): listComments("acme/api", 7) shows "new" for id 11 and the other comment unchanged
@Test void updateComment_missing_throwsNotFound() { }           // comment id 999 on PR 7 -> VcsNotFoundException
@Test void updateComment_commentOfOtherPr_throwsNotFound() { }  // id 11 lives on PR 7; updateComment("acme/api", 8, 11, "x") -> VcsNotFoundException, comment 11 unchanged
@Test void setCommitStatus_postsContextStateAndDescription() { }  // state SUCCESS, context "emitkit/preview": POST /repos/acme/api/statuses/{sha} body {"state":"success","context":"emitkit/preview","description":"d","target_url":"u"}
@Test void setCommitStatus_nullTargetUrl_sendsNoTargetUrl() { }  // the recorded request body has no non-null target_url (read it with WireMock findAll + Jackson; kohsuke may send null or omit it)
@Test void setCommitStatus_allStates_mapOneToOne() { }          // PENDING, SUCCESS, FAILURE, ERROR -> "pending", "success", "failure", "error"
@Test void listPullRequestFiles_returnsAllPages() { }           // page 1 has 100 files and a Link rel="next" header, page 2 has 1: 101 PullRequestFile entries, status strings as GitHub sends them
@Test void inMemory_commitStatuses_recordedInCallOrder() { }    // PENDING then SUCCESS on the same sha -> [PENDING, SUCCESS]
@Test void inMemory_commentAuthorIsLogin_idsIncrease() { }      // two comment(...) calls: ids 1 and 2, author InMemoryVcsClient.LOGIN, comments(repo, pr) still gives the two bodies
@Test void inMemory_addComment_seedsOtherAuthorWithoutRecordingACall() { }  // addComment("acme/api", 1, "mallory", "hi"): listComments shows author "mallory"; calls("comment") is empty
@Test void inMemory_failNextOnNewMethods_throws() { }
@Test void rateLimited_newMethods_areGuarded() { }              // RateLimitedVcsClientTest.everyMethodExceptRateLimit_isGuarded gains listComments, updateComment, setCommitStatus and listPullRequestFiles: with the quota exhausted each throws VcsRateLimitException and the fake saw no call
```

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :vcs:test --tests '*GitHubVcsClientCommentsTest' --tests '*InMemoryVcsClientTest' --tests '*RateLimitedVcsClientTest'`

- [ ] **Step 3: Implement**

1. Add the three records and the enum in `dev.emitkit.vcs`. Each gets a one-line Javadoc.
2. Add the four methods to `VcsClient` with the Javadoc in Interfaces.
3. `GitHubVcsClient`: implement each method in the same style as `comment` (wrap `IOException | GHException` with `GitHubErrors.map`).
   - `listComments`: `github.getRepository(repo).getIssue(prNumber).getComments()` (oldest first, all pages) mapped to `new IssueComment(c.getId(), c.getBody(), c.getUserName())`. Use `getUserName()` (it reads the login already in the payload; it is `@Deprecated`, so add `@SuppressWarnings("deprecation")` with a one-line reason); `getUser()` would make one extra API call per comment.
   - `updateComment`: list the PR's comments, pick the one with `getId() == commentId`, call `update(body)` (one `PATCH /repos/{repo}/issues/comments/{id}`). No such id on that PR: `throw new VcsNotFoundException("comment not found: " + commentId)`.
   - `setCommitStatus`: `github.getRepository(repo).createCommitStatus(sha, GHCommitState.valueOf(state.name()), targetUrl, description, context)` (the enum names match one to one).
   - `listPullRequestFiles`: `getRepository(repo).getPullRequest(prNumber).listFiles().withPageSize(100)` mapped to `new PullRequestFile(f.getFilename(), f.getStatus())`, across all pages.
4. `RateLimitedVcsClient`: each new method calls `guard()` and then delegates, the same as its neighbours (`guard()` checks the stored quota; it does not take a permit).
5. `InMemoryVcsClient`: per `Repo`, `comments` becomes `Map<Integer, List<IssueComment>>` (keep the existing PR-exists check in `comment`), and add `Map<String, List<CommitState>>` keyed by sha and `Map<Integer, List<PullRequestFile>>` keyed by PR. `updateComment` on an unknown PR or comment id throws `VcsNotFoundException`, like the other fake methods. Replace the comment record in the list (`IssueComment` is immutable).

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :vcs:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(vcs): comments, commit statuses and PR files on VcsClient"`

### Task 3: OpenAPI contract for the run fields

- [ ] **Step 1: Write the failing test**

`OpenApiSnapshotTest` already compares the generated document with the committed `frontend/openapi.json`. After Task 1 it fails because `RunSummary` and `RunDetail` gained `sourceRef` and `previewPrNumber` and `RunTrigger` gained `SCHEDULE` and `PR_PREVIEW`. That failure is this step's test.

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :api-app:test --tests '*OpenApiSnapshotTest'`

- [ ] **Step 3: Implement**

Run `scripts/export-openapi.sh`. Commit the regenerated `frontend/openapi.json` and `frontend/src/lib/api/generated/schema.d.ts`. Then, from `frontend/` (Node 22): add the two labels to `TRIGGER_LABEL` in `features/project-overview/format.ts`, add `sourceRef: null, previewPrNumber: null` to the `RunSummary` / `RunDetail` fixtures listed under Files, and run `pnpm tsc --noEmit` until it is clean. The Runs filter list `RUN_TRIGGERS` (`features/runs/schemas.ts`) is left as is: offering Schedule and PR preview as filters belongs with the UI of SCH-03 and PRV-03.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :api-app:test --tests '*OpenApiSnapshotTest'` and `cd frontend && pnpm vitest run src/features/runs src/features/run src/features/project-overview && pnpm tsc --noEmit`

- [ ] **Step 5: Commit**: `git commit -m "chore(api): regenerate OpenAPI and client for run model v2"`

---

## Done when

- [ ] All tasks above are committed on `ticket/run-06`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. Existing run and webhook tests pass with the new trigger values.
- [ ] Existing rows are unchanged: their `trigger` values still pass the new CHECK, and the new columns read as null.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start: the `RunTrigger` values, the two entity fields and setters, the `VcsClient` methods with their signatures (note `updateComment` takes the PR number), `CommitState`, and the fake's `LOGIN`, `addComment`, `commitStatuses` and `setPullRequestFiles`. Also list the `TRIGGER_LABEL` entries for `SCHEDULE` and `PR_PREVIEW` in `features/project-overview/format.ts`.
