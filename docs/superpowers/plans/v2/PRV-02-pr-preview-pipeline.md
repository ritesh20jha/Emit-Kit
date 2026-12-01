# PRV-02 · Worker: preview mode, PR comment, commit status

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make the worker run `PR_PREVIEW` runs as read-only previews: fetch the spec at the head SHA, run the pipeline, never commit, push or tag, post or update one PR comment, and set the `emitkit/preview` commit status.

**Lane:** WRK · **Depends on:** [RUN-06](RUN-06-run-model-v2.md), [SRC-04](SRC-04-worker-per-source.md) · **Size budget:** ~900 changed lines (hard limit 1000; if the diff nears it, leave out the `GenerationJobListener.failInternal` call and report it) · **Branch:** `ticket/prv-02`

**Spec:** v2 §5.2, §11 (single comment per source) · **Flag:** `PR_PREVIEWS` (inherited: a `PR_PREVIEW` run exists only when PRV-01 created it with the flag on, so the worker does not check the flag again)

**Global constraints & review focus:** see [README](README.md). They apply to every task below. Pinned tests: `previewRun_neverCommitsOrTags` and `secondRun_updatesSameComment` (this ticket).

---

## Files
- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/PreviewComment.java` (renders the comment; builds the per-source marker)
- Create: `backend/worker-app/src/main/resources/templates/preview-comment.mustache`
- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/PreviewReporter.java` (public, non-final `@Component`: comment upsert and commit status)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/CommitOutputStep.java` (preview branch first; the normal path unchanged)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/BreakingGateStep.java` (preview never parks and never fails)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/FetchSpecStep.java` (a `PR_PREVIEW` run reads at `run.getSourceRef()`)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/PrBody.java` (`count` becomes package-private so `PreviewComment` can reuse it)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/pipeline/PipelineRunner.java` (pending after RUNNING, error on a failed step; new last constructor parameter `PreviewReporter` on **both** constructors, after any parameter ANL-01 or SRC-04 added)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/messaging/RetryRouter.java` (`giveUp` posts the error status) and `GenerationJobListener.java` (`failInternal` posts it); both take `PreviewReporter` as a new constructor parameter
- Modify (tests, new constructor parameter): the `new PipelineRunner(` call sites (`WRK01PipelineRunnerTest`, `WRK03FetchParseTest`, `WRK05BreakingGateTest`, `WRK11RetryCancelIT`); `WRK11RetryCancelIT` also adds `PreviewReporter` to its `@Import` list
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/steps/PreviewCommentTest.java`, `PreviewReporterTest.java`, `PRV02PreviewStepsTest.java` (no database, no Docker: `InMemoryVcsClient`, a work dir on disk and hand-written fakes, the style of `WRK09CommitOutputTest`; the worker tests do not use Mockito)
- Test: add cases to `WRK01PipelineRunnerTest` and `WRK11RetryCancelIT`

## Interfaces
- **Consumes:**
  - From RUN-06 (`VcsClient`): `listComments(String repo, int prNumber)` returning `List<IssueComment>` (`IssueComment(long id, String body, String author)`, oldest first); `updateComment(String repo, int prNumber, long commentId, String body)` (takes the PR number; kohsuke can update a comment only after listing that PR's comments); `comment(String repo, int prNumber, String body)` (existing); `setCommitStatus(String repo, String sha, String context, CommitState state, String description, @Nullable String targetUrl)`; `CommitState {PENDING, SUCCESS, FAILURE, ERROR}`; `InMemoryVcsClient` (test fixture, **RUN-06 owns it; this ticket does not edit it**): `LOGIN = "emitkit-bot"` (author of every comment made through `comment(...)`), `addComment(String repo, int prNumber, String author, String body)` (seeds a comment by another user), `commitStatuses(repo, sha)`, `setPullRequestFiles(repo, prNumber, files)`; `RunTrigger.PR_PREVIEW`; `GenerationRun.getSourceRef()` (the head sha) and `getPreviewPrNumber()`.
  - From SRC-04: `RunContext.source()` (a `SpecSource`; `getSlug()`, `isDefault()`) and `OutputLayout.outputDir(String configOutputDir, SpecSource)` (package `dev.emitkit.worker.steps`). The baseline for DIFF_SPEC is the last successful non-dry-run of the same spec source. Preview runs are dry runs, so they never become a baseline. No change to DIFF_SPEC is needed here.
  - Existing: `CalcVersionStep.Output(String version, boolean changed)`; `PackageArtifactStep.target(project, ctx)` and `Target(repo, branch)`; `PackageArtifactStep.readContents`, `WorkDir.manifest`, `ManifestBuilder.plan`; `CommitOutputStep.parseDiff`; `LintResultRepository.countBySeverity(runId)`; `PrBody.lines(diff)` and `PrBody.load(name)`; `SpecDiff.hasBreaking()`; `ProjectConfig.getBreakingGate()` and `BreakingGate`; `User.getLogin()` and `UserRepository`; `VcsProvider.forProject(project.getCreatedBy())`; `ProjectRepository`; `StepOutputs`; `ErrorCode.INTERNAL`; the `emitkit.web.base-url` property `CommitOutputStep` reads.
- **Produces:**
  - **One comment per spec source, found by its marker and its author.** `PreviewComment.marker(SpecSource source)` returns `<!-- emitkit:preview -->` for the default source and `<!-- emitkit:preview:{slug} -->` for every other one (a slug is `[a-z0-9-]`, so it cannot break the HTML comment). The comment body starts with its marker on the first line. `PreviewReporter` updates only a comment that (a) starts with this exact marker line and (b) was written by the token's own GitHub user: `comment.author()` equals, ignoring case, `User.getLogin()` of `project.getCreatedBy()`, whose OAuth token posts the comments (`forProject(createdBy)`). A comment with the marker from anyone else is left alone and a new comment is created. After a GitHub rename of the creator the old comment is not recognised and one new comment is created; that is accepted.
  - **One commit status per spec source.** Context `emitkit/preview` for the default source and `emitkit/preview:{slug}` for the others, so a passing source cannot hide a blocked one. Target URL = the run link. Description at most 140 characters, for example `"No breaking changes"`, `"1 breaking change; policy BLOCK"`, `"Preview failed: SPEC_INVALID"`.
    - `PENDING` when the run starts. `FAILURE` when `diff.hasBreaking()` and `config.getBreakingGate() == BLOCK`. `SUCCESS` otherwise, including `ALLOW` and `REQUIRE_APPROVAL` with breaking changes (a preview is never parked). `ERROR` when the run fails.
    - The run itself ends `SUCCESS` even when the status is `FAILURE`. The commit status carries the gate result.
  - `PreviewReporter` (public, non-final, `@Component`, `@ConditionalOnProperty(prefix = "emitkit.worker.pipeline", name = "enabled", havingValue = "true")`). Constructor `PreviewReporter(GenerationRunRepository runs, ProjectRepository projects, UserRepository users, VcsProvider vcsProvider, @Value("${emitkit.web.base-url:http://localhost:5173}") String webBaseUrl)`. Methods:
    - `public void pending(GenerationRun run)`: does nothing unless `run.getTrigger() == PR_PREVIEW`. Best effort: any `RuntimeException` is logged at WARN (run id and exception class only) and swallowed.
    - `public void error(String runId, String code)`: loads the run; does nothing unless it is a `PR_PREVIEW` run. Best effort, like `pending`. It loads the project and its own client, so `RetryRouter` and `GenerationJobListener` can call it without a `RunContext`.
    - `public Result finish(RunContext ctx, String version, boolean changed, SpecDiff diff, List<SeverityCount> lint, List<CommitFile> changedFiles)` with `record Result(CommitState state, boolean commentCreated)`: upserts the comment, then sets the final status. It is **not** best effort: a transient VCS error propagates, so the run stays RUNNING and the redelivery posts again. The upsert is idempotent.
  - Preview behaviour, by step:
    - Run start (`PipelineRunner`, right after the run is set RUNNING): `previews.pending(run)`, only when `COMMIT_OUTPUT` has no saved output yet, so a resumed run cannot turn a finished status back to pending.
    - `FETCH_SPEC`: for `trigger == PR_PREVIEW` with a non-null `sourceRef`, that sha replaces the branch-head lookup (`commitSha = run.getSourceRef()`, no `branchHead` call). Other runs are unchanged, whatever their `sourceRef`.
    - `BREAKING_GATE`: for `PR_PREVIEW`, returns `Continue(new Output(count))` before the policy is read: no approval row, no failure. The breaking changes are shown in the comment.
    - `COMMIT_OUTPUT`: for `PR_PREVIEW`, runs the preview branch. It never calls `createBranch`, `commitTree`, `putFile`, `openPr`, `createTag` or `deleteBranch`. The check comes before the existing dry-run early return.
    - `FINALIZE`: unchanged. `release = changed && !dryRun` is false for previews, so no version row is written.
    - Run failure: `PipelineRunner` on `StepResult.Fail`, `RetryRouter.giveUp` and `GenerationJobListener.failInternal` each call `previews.error(runId, code)` after the run is marked FAILED (`code` = the failing `ErrorCode` name; `INTERNAL` for the listener). Without the last two a run that ran out of retries would leave `emitkit/preview` pending forever.
  - `CommitOutputStep` preview branch, in order:
    1. A preview run with `getPreviewPrNumber() == null` or `getSourceRef() == null` fails with `ErrorCode.INTERNAL`, "preview run has no PR number or head sha".
    2. `ctx.checkCancelled()`.
    3. Changed files against the target branch, the same computation as the normal path (`ManifestBuilder.plan` against `vcs.listBlobShas(target.repo(), target.branch(), "")`), moved into a private method both paths call.
    4. `previews.finish(ctx, calc.version(), calc.changed(), diff, lint, changed)`. `calc` is the saved `CALC_VERSION` output; `diff` is `parseDiff(run.getDiffSummary())`; `lint` is `lintResults.countBySeverity(runId)`.
    5. Returns `StepResult.Continue(new PreviewOutput(String state, int changedFiles))`, with `PreviewOutput` a public record in `CommitOutputStep`.
  - Comment (`PreviewComment.render(View)`): first line the marker. Then a heading with the source slug and the first 7 characters of the head sha; the version line (`Next version: X` when `changed`, else `No version change (X)`); a "Breaking changes" list (only when there are breaking lines; `PrBody.lines(diff)` filtered by `breaking()`, at most 50 lines, then `…and N more`, so the comment stays far below GitHub's 65 536 character limit); lint counts (`ERROR`, `WARNING`, `INFO`); a table "Output | Files" with one row per first path segment of the changed files **after** the source's output directory (`OutputLayout.outputDir(config.getOutputDir(), source)`, slashes normalised, as `SyntaxCheckStep.languagesOf` does), for example `sdk`, `mcp`; a link `{webBaseUrl}/runs/{runId}`. A PR whose changes alter no output still gets the comment, with an empty table replaced by "No generated files change."
  - Comment upsert, in order: `listComments(repo, prNumber)`; the first comment that starts with the marker line and has the right author is updated with `updateComment(repo, prNumber, comment.id(), body)`; if none, `comment(repo, prNumber, body)` creates one. Repo: `ctx.project().getRepoFullName()`. PR number: `run.getPreviewPrNumber()`.
  - A cancelled run (a superseded run is cancelled by PRV-01) never reaches the comment, because `checkCancelled` throws first.

## Tasks

### Task 1: Renderer for the preview comment
- [ ] **Step 1: Write the failing test** (`PreviewCommentTest`, plain JUnit + AssertJ)

```java
@Test void defaultSource_markerIsPlain() {
  assertThat(PreviewComment.marker(defaultSource())).isEqualTo("<!-- emitkit:preview -->");
}
@Test void otherSource_markerCarriesSlug() {
  assertThat(PreviewComment.marker(source("billing"))).isEqualTo("<!-- emitkit:preview:billing -->");
}
@Test void render_firstLineIsTheMarker_andHasVersionLintCountsAndRunLink() {
  // "Next version: 1.3.0" when changed, "No version change (1.2.0)" otherwise; Errors/Warnings/Info counts; {WEB}/runs/{id}
}
@Test void breakingSection_absentWhenNoBreakingLines() { }
@Test void breakingSection_cappedAtFiftyLines_thenNMore() {
  // 120 breaking lines -> 50 listed, then "…and 70 more"; the body is under 20 000 characters
}
@Test void changedFilesTable_countsByFirstSegmentUnderTheOutputDir() {
  // outputDir ".emitkit/", files .emitkit/sdk/typescript/a.ts, .emitkit/sdk/python/b.py, .emitkit/mcp/index.ts -> sdk: 2, mcp: 1
  // for source "billing" the dir is ".emitkit/billing/" and the same relative paths give the same rows
}
@Test void noChangedFiles_saysNoGeneratedFilesChange() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run (from `backend/`): `./gradlew :worker-app:test --tests '*PreviewCommentTest'`

- [ ] **Step 3: Implement** `PreviewComment` (package-private, final, static `marker` and `render`) using `PrBody.load("preview-comment.mustache")`, which is package-private and reuses the non-escaping compiler. View record: `View(String marker, String sourceSlug, String shortSha, String versionLine, boolean hasBreaking, List<PrBody.Line> breaking, long moreBreaking, long errors, long warnings, long infos, List<OutputRow> outputs, String runUrl)` and `OutputRow(String output, long files)`. Make `PrBody.count` package-private. Template sections `{{#hasBreaking}}` and `{{#outputs}}`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :worker-app:test --tests '*PreviewCommentTest'`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): render the preview PR comment"`

### Task 2: PreviewReporter (comment upsert and commit status)
- [ ] **Step 1: Write the failing test** (`PreviewReporterTest`; `InMemoryVcsClient` for the VCS, `java.lang.reflect.Proxy` stubs for `UserRepository`, `ProjectRepository`, `GenerationRunRepository` and `VcsProvider`, as `WRK01PipelineRunnerTest.FakeVcs` does; the creator's login is `InMemoryVcsClient.LOGIN`)

```java
@Test void noExistingComment_createsOne() { }
@Test void existingOwnComment_isUpdatedInPlace() { }               // addComment(author LOGIN, marker body) -> updateComment, still one comment
@Test void sameMarkerFromAnotherUser_isNotUpdated_newCommentCreated() {
  // addComment(author "mallory", body starting with the marker) -> that comment is unchanged; a second comment by LOGIN exists
}
@Test void loginMatch_ignoresCase() { }                             // author "Emitkit-Bot" matches
@Test void commentsWithoutMarkerOrWithAnotherSourcesMarker_areIgnored() { }
@Test void twoSources_oneCommentAndOneStatusContextEach() {
  // default -> context "emitkit/preview"; billing -> context "emitkit/preview:billing"; each comment updated on its own next run
}
@Test void blockedBreaking_setsFailure() { }
@Test void breakingUnderAllowOrRequireApproval_setsSuccess() { }
@Test void pending_setsPendingOnTheHeadSha_vcsFailureIsSwallowed() { }
@Test void error_setsErrorWithCodeInDescription_vcsFailureSwallowed() { }  // "Preview failed: SPEC_INVALID"
@Test void pendingAndError_onNonPreviewRun_makeNoVcsCall() { }
@Test void description_truncatedTo140() { }
@Test void finish_vcsFailure_propagates() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :worker-app:test --tests '*PreviewReporterTest'`

- [ ] **Step 3: Implement** `PreviewReporter` as in **Produces**. The login comes from `users.findById(project.getCreatedBy()).map(User::getLogin)`; no login (user deleted) means no comment is ever matched, so a new one is created. The status context and the description are small private methods.  `InMemoryVcsClient` is used as RUN-06 left it; add nothing to it.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :worker-app:test --tests '*PreviewReporterTest'`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): post or update the preview comment and commit status"`

### Task 3: Preview mode in the steps
- [ ] **Step 1: Write the failing test** (`PRV02PreviewStepsTest`, set up like `WRK09CommitOutputTest`: `InMemoryVcsClient`, `WorkDir` on a temp dir, a fake run repository, a real `PreviewReporter` over the fakes)

```java
@Test void previewRun_neverCommitsOrTags() {
  // PR_PREVIEW run with 3 changed files: vcs.calls() holds none of createBranch, commitTree, putFile, openPr, createTag, deleteBranch;
  // vcs.branches(REPO) == {main}; vcs.prs() empty; vcs.tags(REPO) empty; run.getBranchName() null;
  // the step returns Continue(PreviewOutput("SUCCESS", 3))
}
@Test void secondRun_updatesSameComment() {
  // execute with sha A, then with sha B: listComments has exactly 1 comment, its body shows B's short sha;
  // calls("comment") has size 1 and calls("updateComment") has size 1
}
@Test void cancelledRun_neverPostsComment() { }                     // cancellation flagged -> CancelledException, no comment, no status
@Test void previewWithoutPrNumber_failsInternal() { }
@Test void fetchSpec_previewReadsAtSourceRef() { }                  // getFile called with ref == sourceRef; branchHead not called; run.commitSha == sourceRef
@Test void fetchSpec_nonPreviewRun_ignoresSourceRef() { }           // MANUAL run with sourceRef set still reads the branch head
@Test void breakingGate_preview_continuesUnderBlockAndRequireApproval() { }   // no approval row, run not AWAITING_APPROVAL, status stays RUNNING
@Test void breakingGate_nonPreviewUnderBlock_stillFails() { }       // v1 behaviour unchanged
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :worker-app:test --tests '*PRV02PreviewStepsTest'`

- [ ] **Step 3: Implement**
  - `FetchSpecStep`: when `run.getTrigger() == RunTrigger.PR_PREVIEW && run.getSourceRef() != null`, `commitSha = run.getSourceRef()` and skip `branchHead`; otherwise the existing lookup. The rest of the step is unchanged.
  - `BreakingGateStep`: directly after `count` is computed, `if (run.getTrigger() == RunTrigger.PR_PREVIEW) return new StepResult.Continue(new Output(count));`.
  - `CommitOutputStep`: inject `PreviewReporter` (new constructor parameter). At the top of `execute`, after `GenerationRun run = ctx.run();`, `if (run.getTrigger() == RunTrigger.PR_PREVIEW) return preview(ctx, run);`. Move the changed-file computation from the normal path into a private method `changedAgainstTarget(ctx, runId, target)` and call it from both paths; the normal path's behaviour is unchanged. Update the `new CommitOutputStep(` call in `WRK09CommitOutputTest` (and any other test that builds it).

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :worker-app:test --tests '*PRV02PreviewStepsTest' --tests '*WRK09CommitOutputTest' --tests '*WRK05BreakingGateTest' --tests '*WRK03FetchParseTest'`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): preview mode in fetch, gate and commit steps"`

### Task 4: Pending and error statuses on every run path
- [ ] **Step 1: Write the failing test**

```java
// WRK01PipelineRunnerTest (a PreviewReporter subclass built with null repositories that records pending(...) and error(...) calls)
@Test void previewRun_postsPendingBeforeTheFirstStep() { }
@Test void previewRun_resumedAfterCommitOutputSaved_doesNotPostPending() { }
@Test void previewRun_failedStep_postsErrorWithTheErrorCode() { }
// WRK11RetryCancelIT (the real PreviewReporter over the Fakes' InMemoryVcsClient; seed a PR_PREVIEW run with sourceRef and previewPrNumber)
@Test void previewRun_retriesSpent_postsErrorStatus() { }          // commitStatuses(repo, sha) ends with ERROR after giveUp
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :worker-app:test --tests '*WRK01PipelineRunnerTest' --tests '*WRK11RetryCancelIT'`

- [ ] **Step 3: Implement**
  - `PipelineRunner.run`: after the RUNNING update, `if (!StepOutputs.has(run.getStepOutputs(), StepName.COMMIT_OUTPUT)) previews.pending(run);`. In the `StepResult.Fail` case, inside the `if (update(...).isPresent())` block, call `previews.error(runId, f.code().name())`. Both are no-ops for non-preview runs (the guard lives in `PreviewReporter`). Append `PreviewReporter previews` to both constructors and pass a recording subclass or a real instance from the four test call sites.
  - `RetryRouter.giveUp`: after the FAILED update succeeds, `previews.error(runId, failure.code().name())`. `GenerationJobListener.failInternal`: after the update succeeds, `previews.error(runId, ErrorCode.INTERNAL.name())`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :worker-app:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): preview commit status on start and on every failure path"`

---

## Done when

- [ ] All tasks above are committed on `ticket/prv-02`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. The v1 normal path (non-preview runs) produces the same commits, PRs and comments as before.
- [ ] `previewRun_neverCommitsOrTags` and `secondRun_updatesSameComment` pass (README review focus 5).
- [ ] PR previews run only with `PR_PREVIEWS` on (inherited from PRV-01); nothing changes for other runs.
- [ ] PR description lists what this ticket **Produces** (the per-source marker and status context, the author check) so dependent tickets can start, and notes the deviation: one status context per source.
