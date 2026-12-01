# SRC-05 · Webhooks per source: push fan-out and slugged tags

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A push to the default branch starts one run per REPO_FILE spec source whose file changed, and a merged run tags its version with its source's slugged tag (`{slug}/sdk/v{x}`). The `default` source keeps `sdk/v{x}`.

**Lane:** API · **Depends on:** [SRC-03](SRC-03-scope-endpoints-by-source.md) · **Size budget:** ~450 changed lines (hard limit 1000) · **Branch:** `ticket/src-05`

**Spec:** v2 §3 (Webhook push, Versions and tags) · **Flag:** none. A second source exists only after SRC-02 (behind `MULTI_SPEC`). With one source, behaviour is v1's.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Modify: `backend/api-app/src/main/java/dev/emitkit/api/webhooks/PushHandler.java` (fan-out per source)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/webhooks/MergeTagHandler.java` (tag names from the run's source)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/webhooks/WebhookOutcome.java` (`runIds` list)
- Test: `backend/api-app/src/test/java/dev/emitkit/api/webhooks/SRC05WebhooksPerSourceIT.java`
- Existing test kept green: `backend/api-app/src/test/java/dev/emitkit/api/webhooks/HOOK02PushMergeIT.java`, `HOOK01WebhookIT.java`
- Contract: only if the webhook response is in the OpenAPI document. Run `scripts/export-openapi.sh` and commit any change.

## Interfaces

- **Consumes** (from SRC-01): `SpecSourceRepository.findByProjectIdOrderByCreatedAtAscIdAsc`, `SpecSource.getKind()`, `getSpecPath()`, `getId()`, `tagPrefix(String product)`, `SpecSourceKind.REPO_FILE`. `GenerationRun.getSpecSourceId()`.
- **Consumes** (from SRC-03): `RunService.create(SpecSource, RunTrigger, boolean, String userId, String parentRunId)`.
- **Produces:**
  - Push response, when at least one source's file changed:
    ```json
    { "status": "queued", "runId": "01J…", "runIds": ["01J…", "01J…"] }
    ```
    `runId` is the first of `runIds` and is kept for v1 clients. `runIds` lists one run per matched source, in `createdAt` order of the sources. The `pushToDefaultBranchTouchingSpec_createsOneWebhookRun` response is therefore unchanged for a v1 project.
  - Push response, when no REPO_FILE source's path was touched: `{ "status": "ignored", "reason": "spec-not-changed" }`, as in v1. Other reasons (`repo`, `branch`) are unchanged.
  - Tags on merge of a run's pull request, where `{prefix}` is `source.tagPrefix(product)`:
    - SDK: `{prefix("sdk")}{version}`. For `default` this is `sdk/v1.2.0`. For `billing-api` it is `billing-api/sdk/v1.2.0`.
    - MCP, when the run's config outputs include `MCP`: `{prefix("mcp")}{version}`. For `default` `mcp/v1.2.0`, for `billing-api` `billing-api/mcp/v1.2.0`.
  - `WebhookOutcome(String status, @Nullable String reason, @Nullable String runId, @Nullable List<String> runIds)`, with `queued(List<String> runIds)`. The existing `queued(String runId)` builds a one-element list.
  - URL sources are never matched by a push. They run on demand or on a schedule (SCH).

## Tasks

### Task 1: Push fans out to one run per changed REPO_FILE source

- [ ] **Step 1: Write the failing test** (`SRC05WebhooksPerSourceIT`, same setup helpers as `HOOK02PushMergeIT`; two sources on one project: default `openapi.yaml`, billing `specs/billing.yaml`)

```java
@Test void pushTouchingBothSpecFiles_createsOneRunPerSource() {
  // push to default branch, commits[].modified = ["openapi.yaml", "specs/billing.yaml"]
  // -> 200 status "queued", runIds size 2; runs have default and billing source ids
}
@Test void pushTouchingOnlyBillingSpec_createsOneRunForBilling() {
  // commits[].modified = ["specs/billing.yaml"] -> runIds size 1, billing source id
}
@Test void pushNotTouchingAnySpec_ignoredSpecNotChanged() {
  // commits[].modified = ["README.md"] -> 200 "ignored", reason "spec-not-changed", no run created
}
@Test void urlSource_notMatchedByPush() {
  // URL source with a url; a push touching nothing else -> no run for the URL source
}
@Test void singleSourceProject_responseMatchesHook02() {
  // default only; push touching openapi.yaml -> runId set, runIds == [runId]
}
@Test void fanOut_secondRunFails_firstRunRolledBack() {
  // RunService.create throws on the billing source -> no generation_runs row exists for the project, no job published,
  // and the delivery id is released (GitHub's redelivery then creates both runs, not a duplicate of the first)
}
@Test void redeliveredDeliveryId_createsNoSecondFanOut() {
  // same X-GitHub-Delivery twice -> second answer "duplicate"; still exactly two runs
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*SRC05*'`

- [ ] **Step 3: Implement**
  - `PushHandler.handle`: keep the repo and branch checks. Collect the changed paths once into a `Set<String>` from `commits[].added|modified|removed`. Iterate `specSources.findByProjectIdOrderByCreatedAtAscIdAsc(project.getId())`, keep `kind == REPO_FILE` with `changed.contains(source.getSpecPath())`. If the list is empty, return `WebhookOutcome.ignored("spec-not-changed")`. Otherwise create all the runs in **one transaction** (inject `PlatformTransactionManager`, use a `TransactionTemplate` as `JobPublisher` does; `RunService.create` is `@Transactional` and joins it, and `publishAfterCommit` then sends the jobs after the single commit). `GitHubWebhookController` releases the delivery id when `handle` throws, so GitHub's redelivery must find either no runs or all of them, never a first run without its siblings. Call `runs.create(source, RunTrigger.WEBHOOK, false, null, null)` per source and return `WebhookOutcome.queued(ids)`.
  - `WebhookOutcome`: add `runIds`, `queued(List<String>)`. Keep `@JsonInclude(NON_NULL)`.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(api): push creates one run per changed spec source"`

### Task 2: Merge tags use the run's source

- [ ] **Step 1: Write the failing test**

```java
@Test void mergedDefaultRun_tagsSdkVersionUnchanged() {
  // default run version 1.2.0 merged -> createTag(repo, "sdk/v1.2.0", mergeSha)
}
@Test void mergedBillingRun_tagsSlugged() {
  // billing run version 1.2.0 merged -> createTag(repo, "billing-api/sdk/v1.2.0", mergeSha)
  // and no "sdk/v1.2.0" tag is created
}
@Test void mergedBillingRunWithMcpOutput_tagsSluggedMcp() {
  // config outputs include MCP -> also createTag(repo, "billing-api/mcp/v1.2.0", mergeSha)
}
@Test void tagExists_stillOk200() { }
```

Use the same fake VCS client as `HOOK02PushMergeIT` to record `createTag` calls.

- [ ] **Step 2: Run it — expect FAIL**

- [ ] **Step 3: Implement**
  - `MergeTagHandler`: inject `SpecSourceRepository`. `tagsFor(run)` loads `specSources.findById(run.getSpecSourceId())`. If the id is null (a run written before V11), fall back to the project's default source via `findDefault(run.getProjectId())`. Build the tags from `source.tagPrefix("sdk") + run.getSdkVersion()`, and the MCP tag from `source.tagPrefix("mcp") + run.getSdkVersion()` when the config includes `MCP`. Keep the existing repo and run checks.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(api): slugged release tags for non-default spec sources"`

### Task 3: Regression and contract

- [ ] **Step 1: Run the v1 webhook suite**: `cd backend && ./gradlew :api-app:test --tests '*HOOK0*'`. Expect PASS with no change to `HOOK01WebhookIT` or `HOOK02PushMergeIT`.
- [ ] **Step 2: Contract check**: `scripts/export-openapi.sh && git diff --exit-code -- frontend/openapi.json frontend/src/lib/api/generated/`. Commit the regenerated files only if the diff is not empty.
- [ ] **Step 3: Commit** (only if files changed): `git commit -m "chore(api): export OpenAPI for webhook run ids"`

---

## Done when

- [ ] All tasks above are committed on `ticket/src-05`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the full v1 suite.
- [ ] `HOOK02PushMergeIT` passes unchanged.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start (push response with `runIds`, slugged tag names).
