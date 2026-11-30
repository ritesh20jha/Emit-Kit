# PRV-02 · Worker: preview mode, PR comment, commit status

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make the worker run `PR_PREVIEW` runs as read-only previews: fetch the spec at the head SHA, run the pipeline, never commit, push or tag, post or update one PR comment, and set the `emitkit/preview` commit status.

**Lane:** WRK · **Depends on:** [RUN-06](RUN-06-run-model-v2.md), [SRC-04](SRC-04-worker-per-source.md) · **Size budget:** ~800 changed lines (hard limit 1000) · **Branch:** `ticket/prv-02`

**Spec:** v2 §5.2, §11 (single comment) · **Flag:** `PR_PREVIEWS` (inherited: a `PR_PREVIEW` run exists only when PRV-01 created it with the flag on, so the worker does not check the flag again)

**Global constraints & review focus:** see [README](README.md). They apply to every task below. Pinned tests: `previewRun_neverCommitsOrTags` and `secondRun_updatesSameComment` (this ticket).

---

## Files
- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/PreviewComment.java` (renders the comment; holds `MARKER`)
- Create: `backend/worker-app/src/main/resources/templates/preview-comment.mustache`
- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/PreviewReporter.java` (public; comment upsert and commit status)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/CommitOutputStep.java` (preview branch first; the normal path unchanged)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/BreakingGateStep.java` (preview never parks and never fails)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/FetchSpecStep.java` (reads at `run.getSourceRef()` when set)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/PrBody.java` (`count` becomes package-private so `PreviewComment` can reuse it)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/pipeline/PipelineRunner.java` (pending after RUNNING, error on failure)
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/steps/PreviewCommentTest.java`
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/steps/PreviewReporterTest.java`
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/pipeline/PRV02PreviewIT.java` (WireMock GitHub, Testcontainers Postgres; same setup as the v1 worker ITs)

## Interfaces
- **Consumes:**
  - From RUN-06 (`VcsClient`): `listComments(String repo, int prNumber)` returning `List<IssueComment>` (record `IssueComment(id, body, author)`); `updateComment(String repo, <id type>, String body)`; `comment(String repo, int prNumber, String body)` (existing); `setCommitStatus(String repo, String sha, String context, CommitState state, String description, String targetUrl)`; `CommitState {PENDING, SUCCESS, FAILURE, ERROR}`; `RunTrigger.PR_PREVIEW`; `GenerationRun.getSourceRef()`, `GenerationRun.getPreviewPrNumber()`.
  - From SRC-04: `RunContext` carries the source; the baseline for DIFF_SPEC is the last successful non-dry-run of the same spec source. Preview runs are dry runs, so they never become a baseline. No change to DIFF_SPEC is needed in this ticket.
  - Existing: `CALC_VERSION` output `CalcVersionStep.Output(String version, boolean changed)`; `PackageArtifactStep.target(project, ctx)` and `Target(repo, branch)`; `CommitOutputStep.changedFiles`, `parseDiff`; `LintResultRepository.countBySeverity(runId)`; `PrBody.lines(diff)`; `SpecDiff.hasBreaking()`; `BreakingGate`; `StepOutputs`; `RunLogger`.
- **Produces:**
  - Preview behaviour, by step:
    - Run start (`PipelineRunner`, right after the run is set RUNNING): for `PR_PREVIEW` runs, `PreviewReporter.pending(...)` posts `emitkit/preview` = `PENDING` on `run.getSourceRef()`. Best effort: a failure is logged at WARN and the run goes on.
    - `FETCH_SPEC`: reads the spec at `run.getSourceRef()`.
    - `BREAKING_GATE`: for `PR_PREVIEW`, returns `Continue(new Output(count))` without creating an approval and without failing. The breaking changes are shown in the comment.
    - `COMMIT_OUTPUT`: for `PR_PREVIEW`, runs the preview branch (below). It never calls `createBranch`, `commitTree`, `openPr`, `createTag` or `putFile`.
    - `FINALIZE`: unchanged. `release = changed && !dryRun` is already false for previews, so no version row is written.
    - Run failure (`PipelineRunner`, on `StepResult.Fail`): for `PR_PREVIEW`, `PreviewReporter.error(...)` posts `ERROR`. Best effort, like `pending`.
  - `CommitOutputStep` preview branch, in order:
    1. `ctx.checkCancelled()`.
    2. Changed files against the target branch, the same computation as the normal path (`ManifestBuilder.plan` against `vcs.listBlobShas(target.repo(), target.branch(), "")`).
    3. `PreviewReporter.finish(ctx, run, calc.version(), calc.changed(), diff, lint, changed)`. This upserts the comment and then sets the status (below). `finish` is not best effort: a transient VCS error propagates, so the run stays RUNNING and the redelivery posts again. The upsert is idempotent.
    4. Returns `StepResult.Continue(new PreviewOutput(String state, int changedFiles))`, where `PreviewOutput` is a public record in `CommitOutputStep`.
  - Comment (`PreviewComment.render(...)`): the first line is the marker `<!-- emitkit:preview -->`. Then: a heading with the source slug and the head sha; the version (`calc.version()`) and whether it changed; a "Breaking changes" list (only when there are breaking lines, using `PrBody.lines(diff)` filtered by `breaking()`); lint counts (`ERROR`, `WARNING`, `INFO` from `SeverityCount`); a table "Output | Files" with one row per top-level path segment of the changed files (for example `sdk`, `mcp`); a link to the run: `{webBaseUrl}/runs/{runId}`.
  - Comment upsert: `listComments(repo, prNumber)`; the first comment whose body contains the marker is updated with `updateComment`; if none, `comment(repo, prNumber, body)` creates it. Repo: `ctx.project().getRepoFullName()`. PR number: `run.getPreviewPrNumber()`.
  - Commit status: context `emitkit/preview`, sha `run.getSourceRef()`, repo `ctx.project().getRepoFullName()`, target URL = the run link.
    - `FAILURE` when `diff.hasBreaking()` and the config's `breakingGate` is `BLOCK`.
    - `SUCCESS` otherwise.
    - `ERROR` on run failure (the Produces above).
    - `PENDING` at start.
    - Description: at most 140 characters. Examples: `"No breaking changes"`, `"1 breaking change; policy BLOCK"`, `"Preview failed: SPEC_INVALID"`.
  - Run status of a successful preview is `SUCCESS` even when the status is `FAILURE`. The commit status carries the gate result; the run itself succeeded.
  - A cancelled run (a superseded run is cancelled by PRV-01) never reaches the comment, because `checkCancelled` throws first.

## Tasks

### Task 1: Renderer for the preview comment
- [ ] **Step 1: Write the failing test** (`PreviewCommentTest`)

```java
@Test void rendersMarkerAsFirstLine() {
  assertThat(PreviewComment.render(view(...)).lines().findFirst()).contains("<!-- emitkit:preview -->");
}
@Test void breakingSection_absentWhenNoBreakingLines() { }
@Test void breakingSection_listsEveryBreakingLine() { }
@Test void changedFilesTable_countsByFirstPathSegment() {
  // sdk/typescript/a.ts, sdk/python/b.py, mcp/index.ts -> sdk: 2, mcp: 1
}
@Test void lintCounts_fromSeverityCounts() { }
@Test void containsRunLink() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*PreviewCommentTest'`

- [ ] **Step 3: Implement** `PreviewComment` (package-private, final, static `render`) using `PrBody.load("preview-comment.mustache")`, which is package-private and reuses the non-escaping compiler. View record: `View(String marker, String sourceSlug, String sha, String version, boolean changed, boolean hasBreaking, List<PrBody.Line> breaking, long errors, long warnings, long infos, List<OutputRow> outputs, String runUrl)`, and `OutputRow(String output, long files)`. Make `PrBody.count` package-private. Write the template with `{{#hasBreaking}}` and `{{#outputs}}` sections.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*PreviewCommentTest'`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): render the preview PR comment"`

### Task 2: PreviewReporter (comment upsert and commit status)
- [ ] **Step 1: Write the failing test** (`PreviewReporterTest`, with a fake `VcsClient` from the vcs test fixtures)

```java
@Test void noExistingComment_createsOne() { }
@Test void existingCommentWithMarker_isUpdatedInPlace() { }
@Test void commentWithoutMarker_isIgnored() { }
@Test void blockedBreaking_setsFailure() { }
@Test void breakingUnderAllow_setsSuccess() { }
@Test void noBreaking_setsSuccess() { }
@Test void pending_failureOfPostIsSwallowed() { }
@Test void description_truncatedTo140() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*PreviewReporterTest'`

- [ ] **Step 3: Implement** `PreviewReporter` as a `@Component` with `@ConditionalOnProperty(prefix = "emitkit.worker.pipeline", name = "enabled", havingValue = "true")`, like the other steps. Methods:
  - `void pending(GenerationRun run, Project project, VcsClient vcs)` (best effort)
  - `void error(GenerationRun run, Project project, VcsClient vcs, String code)` (best effort)
  - `Result finish(RunContext ctx, GenerationRun run, String version, boolean changed, SpecDiff diff, List<SeverityCount> lint, List<CommitFile> changedFiles)`, where `Result` is `record Result(CommitState state, boolean commentCreated)`.
  The best-effort methods catch `RuntimeException`, log at WARN, and do not rethrow. `finish` does not catch.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*PreviewReporterTest'`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): post or update the preview comment and commit status"`

### Task 3: Preview mode in the pipeline
- [ ] **Step 1: Write the failing test** (`PRV02PreviewIT`, WireMock serves the GitHub endpoints used by the fetch, compare, comment and status calls)

```java
@Test void previewRun_neverCommitsOrTags() {
  // WireMock verify(0, postRequestedFor(urlMatching(".*/git/refs.*"))), verify(0, putRequestedFor(urlMatching(".*/contents/.*"))),
  // verify(0, postRequestedFor(urlMatching(".*/git/tags.*"))), verify(0, postRequestedFor(urlMatching(".*/pulls$")))
  // run ends SUCCESS, dryRun true, sdk_versions has no row for the run
}
@Test void secondRun_updatesSameComment() {
  // run 1: GET comments -> []; POST comments once.
  // run 2: GET comments -> [{id: 7, body: "<!-- emitkit:preview -->..."}]; PATCH comments/7; POST comments still 1 in total.
}
@Test void pendingStatusPostedFirst() {
  // first POST .../statuses/{sha} body state "pending", context "emitkit/preview"
}
@Test void breakingWithBlock_statusFailure() { }
@Test void breakingWithAllow_statusSuccess() { }
@Test void breakingWithRequireApproval_neverParks_noApprovalRow() { }
@Test void specNotFound_runFailed_statusError() { }
@Test void cancelledRun_neverPostsComment() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*PRV02PreviewIT'`

- [ ] **Step 3: Implement**
  - `FetchSpecStep`: when `run.getSourceRef()` is not null, use it as `commitSha`; otherwise keep the existing branch-head lookup.
  - `BreakingGateStep`: directly after `count` is computed, `if (run.getTrigger() == RunTrigger.PR_PREVIEW) return new StepResult.Continue(new Output(count));`.
  - `CommitOutputStep`: at the top of `execute`, after `GenerationRun run = ctx.run();`, `if (run.getTrigger() == RunTrigger.PR_PREVIEW) return preview(ctx, run);`. Move the changed-file computation from the normal path into a private method `changedAgainstTarget(ctx, runId, target)` and call it from both paths. The normal path's behaviour is unchanged.
  - `PipelineRunner.run`: after the RUNNING update, `boolean preview = run.getTrigger() == RunTrigger.PR_PREVIEW; if (preview) previews.pending(run, project, vcs.get());`. In the `StepResult.Fail` case, after `markFailed` succeeds, `if (preview) previews.error(run, project, vcs.get(), f.code().name());`. Inject `PreviewReporter` into the constructor. Update the test constructor used by the existing runner tests.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*PRV02PreviewIT' --tests '*CommitOutputStep*' --tests '*BreakingGateStep*' --tests '*PipelineRunner*'`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): run PR previews read-only with comment and status"`

---

## Done when

- [ ] All tasks above are committed on `ticket/prv-02`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. The v1 normal path (non-preview runs) produces the same commits, PRs and comments as before.
- [ ] PR previews run only with `PR_PREVIEWS` on (inherited from PRV-01); nothing changes for other runs.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start.
