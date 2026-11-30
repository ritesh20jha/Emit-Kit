# PUB-09 · Web: publish from Versions

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** On the Versions tab, let a user publish a version to its manual targets (or re-publish it), and show each registry's job status until it ends.

**Lane:** WEB · **Depends on:** [PUB-07](PUB-07-publish-triggers.md) · **Size budget:** ~450 changed lines (hard limit 1000) · **Branch:** `ticket/pub-09`

**Spec:** v2 §10 (`/projects/$id/versions`: Publish button and publish status per registry) · **Flag:** `DIRECT_PUBLISH` (the button and the status chips are hidden when off)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Modify: `frontend/src/features/versions/VersionsList.tsx` (render the publish button in the header, and the status chips in each row)
- Modify: `frontend/src/features/versions/api.ts` (add `publishVersion`, `publishJobQuery`, `publishLogUrl`)
- Modify: `frontend/src/features/versions/index.ts` (export the new pieces)
- Modify: `frontend/src/lib/api/queryKeys.ts` (add `publishJob(jobId)`)
- Create: `frontend/src/features/versions/PublishButton.tsx` (button, confirm dialog, target list)
- Create: `frontend/src/features/versions/PublishStatusChips.tsx` (one chip per registry with polling)
- Create: `frontend/src/features/versions/publishJobs.ts` (the polling hook: `usePublishJobs(jobIds)`)
- Test: `frontend/src/features/versions/publish.test.tsx`

## Interfaces

- **Consumes:**
  - From [PUB-07](PUB-07-publish-triggers.md):
    - `VersionResponse.publishes: {registry: "NPM"|"PYPI"|"MAVEN_CENTRAL", status: "QUEUED"|"RUNNING"|"SUCCEEDED"|"FAILED"|"SKIPPED", jobId: string, registryUrl: string|null}[]` (newest per registry).
    - `POST /api/v1/versions/{vid}/publish` body `{"targetIds"?: string[]}` → 202 `{"jobs": PublishJobResponse[]}`. Permission `RUN_TRIGGER`.
    - `GET /api/v1/publish-jobs/{jid}` → `PublishJobResponse {id, runId, targetId, generator, registry, status, registryUrl|null, createdAt, finishedAt|null}`. Permission `RUN_VIEW`.
    - `GET /api/v1/publish-jobs/{jid}/log` → `text/plain`.
  - From [PUB-02](PUB-02-publish-targets.md): `GET /api/v1/projects/{id}/publish-targets` → each target has `specSourceId`, `generator`, `registry`, `mode`, `enabled`. The publish dialog lists the targets with `enabled = true` and `mode = MANUAL`, plus the ON_MERGE targets of the version's source (re-publish). The version's source is `VersionResponse`'s source, not present on the type today, so the dialog uses the targets of the source selected in the Versions tab (`?source=` from SRC-08).
  - Existing: `versionsQuery(projectId)`, `VersionResponse`, `changeTypeLabel`, `QueryBody`, `StatusPill`, `Badge`, `ConfirmDialog`, `EmptyState`, `toast` (`frontend/src/ui/toast.ts`), `usePermission("RUN_TRIGGER", orgId)` from `@/lib/auth/permissions`, `useFeature("DIRECT_PUBLISH")` from `@/lib/features`.
- **Produces:**
  - `PublishButton({ projectId, version })`: visible only when `useFeature("DIRECT_PUBLISH")` and `usePermission("RUN_TRIGGER", orgId)`. Opens `ConfirmDialog` titled "Publish {version}?" that lists the target registries as text ("npm, PyPI"). Confirm calls `publishVersion(version.id, targetIds)`. Targets: the MANUAL targets plus the ON_MERGE targets of the source, all enabled. Empty target list: the button is disabled with the text "No enabled publish targets".
  - `PublishStatusChips({ publishes, versionId })`: one chip per registry. Label: `npm`, `PyPI`, `Maven Central`. Status text: `Queued`, `Running`, `Published`, `Failed`, `Skipped`. `SKIPPED` is shown as "Skipped (already published)" and is not styled as an error.
  - Polling: `usePublishJobs(jobIds)` polls each job with `refetchInterval` of 2 s while its status is `QUEUED` or `RUNNING`, and stops once it is `SUCCEEDED`, `FAILED` or `SKIPPED`. Polling stops when the component unmounts.
  - Links, opened with `target="_blank" rel="noopener noreferrer"`: the registry link (`registryUrl`) when set, and "View log" → `publishLogUrl(jobId)`, which returns `${API_BASE}/publish-jobs/${jobId}/log`.
  - The row's chips start from `version.publishes`. A confirmed publish replaces them with the returned jobs, and polling then updates them.

## Tasks

### Task 1: Publish button and confirm dialog

- [ ] **Step 1: Write the failing test**

```tsx
// publish.test.tsx (MSW for the API)
test("publish button hidden with DIRECT_PUBLISH off", async () => { });
test("publish button hidden without RUN_TRIGGER", async () => { });
test("confirm dialog lists the targets before publishing", async () => { });
test("no enabled targets: button disabled with the explanation", async () => { });
test("confirm posts the target ids and shows queued chips", async () => { });
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && pnpm vitest run src/features/versions/publish.test.tsx`

- [ ] **Step 3: Implement**
  - `api.ts`: `publishVersion(versionId, targetIds)` using `api.POST("/versions/{vid}/publish", …)`, and `publishLogUrl(jobId)`. Throw `toAppError` on failure, as the existing queries do.
  - `PublishButton.tsx` and the header of `VersionsList.tsx`: the button sits beside the "Version history" heading, wrapped in `<Feature flag="DIRECT_PUBLISH">`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd frontend && pnpm vitest run src/features/versions/publish.test.tsx`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): publish button on versions"`

### Task 2: Status chips with polling

- [ ] **Step 1: Write the failing test**

```tsx
test("chips start from the version's publishes", async () => { });
test("queued turns to succeeded while polling", async () => { });
test("polling stops once a job is terminal", async () => { });   // journal: no GET after SUCCEEDED
test("skipped reads as Skipped, not Failed", async () => { });
test("failed chip links to the log", async () => { });
test("registry link and log link open in a new tab", async () => { });
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && pnpm vitest run src/features/versions/publish.test.tsx`

- [ ] **Step 3: Implement** `PublishStatusChips.tsx` and `publishJobs.ts` as in **Produces**. Use `StatusPill` for the colour (queued and running as the neutral and in-progress tones, succeeded as success, failed as danger, skipped as neutral). Keep the chip text as the source of truth for screen readers (`aria-live="polite"` on the list).

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd frontend && pnpm vitest run src/features/versions/publish.test.tsx`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): publish status chips with polling"`

### Task 3: Four data states and mobile layout

- [ ] **Step 1: Write the failing test**

```tsx
test("publish list shows a skeleton while loading", async () => { });
test("publish error shows a retry in the row", async () => { });   // 503 from the job endpoint
test("chips wrap at phone width without horizontal scroll", async () => { });  // class assertion: flex-wrap present
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && pnpm vitest run src/features/versions/publish.test.tsx`

- [ ] **Step 3: Implement** the states in `PublishStatusChips` (`Skeleton` while the first job poll is pending, `ErrorState` with retry, empty row when `publishes` is empty and no publish is in flight).

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd frontend && pnpm vitest run src/features/versions && pnpm lint`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): publish status states on versions"`

---

## Done when

- [ ] All tasks above are committed on `ticket/pub-09`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite (the v1 Versions tests still pass with the flag off).
- [ ] The feature is off by default behind `DIRECT_PUBLISH` and on when the flag is on.
- [ ] PR description lists the data-test hooks used (chip labels, "View log", "Publish") so E2E-01 can target them by role and name.
