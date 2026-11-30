# PRV-03 · Web: PR previews setting + preview runs

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Show the PR previews toggle in project settings, a `PR #n preview` badge on preview runs (runs list and run page), hide commit and PR actions for preview runs, and label scheduled runs "Scheduled".

**Lane:** WEB · **Depends on:** [PRV-01](PRV-01-pr-preview-trigger.md) · **Size budget:** ~350 changed lines (hard limit 1000) · **Branch:** `ticket/prv-03`

**Spec:** v2 §5.2, §10 · **Flag:** `PR_PREVIEWS`

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files
- Create: `frontend/src/features/project-settings/PrPreviewsToggle.tsx`
- Create: `frontend/src/features/project-settings/PrPreviewsToggle.test.tsx`
- Create: `frontend/src/features/runs/PreviewBadge.tsx` (shows `PR #n preview` and links to the PR)
- Modify: `frontend/src/features/project-settings/ProjectSettings.tsx` (mounts the toggle inside `<Feature flag="PR_PREVIEWS">`)
- Modify: `frontend/src/features/project-settings/api.ts` (adds `useSetPrPreviews(projectId)`)
- Modify: `frontend/src/features/runs/RunsTable.tsx` (trigger cell: `PreviewBadge` for `PR_PREVIEW`, "Scheduled" for `SCHEDULE`)
- Modify: `frontend/src/features/runs/schemas.ts` (`RUN_TRIGGERS` gains `SCHEDULE`, `PR_PREVIEW`)
- Modify: `frontend/src/features/project-overview/format.ts` (`TRIGGER_LABEL` gains `SCHEDULE: "Scheduled"`, `PR_PREVIEW: "PR preview"`)
- Modify: `frontend/src/features/run/RunHeader.tsx` (preview badge; the PR link is replaced by the badge's link for preview runs)
- Modify: `frontend/src/features/run/RunActions.tsx` (no commit or PR actions for preview runs)
- Test: `frontend/src/features/runs/list.test.tsx` (add cases), `frontend/src/features/run/run.test.tsx` (add cases)

## Interfaces
- **Consumes:**
  - From PRV-01 (REST and generated client): `ProjectDetail.prPreviews: "OFF" | "ON"`; `PATCH /api/v1/projects/{id}/settings` with `{ prPreviews }` → `ProjectDetail`.
  - From RUN-06 (generated client): `RunSummary`/`RunDetail` fields `trigger` (now `"MANUAL" | "WEBHOOK" | "RERUN" | "SCHEDULE" | "PR_PREVIEW"`), `previewPrNumber` (nullable int), `sourceRef`.
  - Existing: `usePermission`, `useFeature`, `<Feature flag>`, `ui/Switch`, `ui/Badge`, `ui/Table`, `toast`, `failureFeedback`, `toAppError` (the pattern in `project-settings/api.ts`).
  - The PR URL: RUN-06's run detail `prUrl`. For preview runs, `prUrl` is the PR of the preview (`previewPrNumber` on the same repo).
- **Produces:**
  - `PrPreviewsToggle` props: `{ project: ProjectDetail }`. Renders a `Switch` labelled "PR previews" with the help text "Generate a preview for pull requests that change a spec file. Previews never commit." Calls `useSetPrPreviews(project.id)` on change. Disabled without `CONFIG_EDIT` (`usePermission("CONFIG_EDIT", project.orgId)`).
  - `useSetPrPreviews(projectId: string)`: `PATCH /projects/{id}/settings`; on success it updates the cached project (`qk.projects.one(projectId)`), the same way `useRegisterWebhook` does.
  - `PreviewBadge` props: `{ previewPrNumber: number; prUrl?: string | null }`. Text `PR #{n} preview`. Renders a link when `prUrl` is set.
  - `RunsTable` trigger cell: `PR_PREVIEW` → `PreviewBadge`; `SCHEDULE` → text "Scheduled"; the existing labels for other triggers are unchanged.
  - `RunActions` for a `PR_PREVIEW` run: no "Open pull request" and no branch link; Cancel stays. Rerun is hidden for preview runs too (a rerun would make a second dry run of the same preview).
  - Flags: the toggle, the badge and the scheduled label sit behind `<Feature flag="PR_PREVIEWS">` where they are PR-specific. The "Scheduled" label is behind `SCHEDULES`, so it shows only when that flag is on and the run exists.

## Tasks

### Task 1: PR previews toggle in project settings
- [ ] **Step 1: Write the failing test** (`PrPreviewsToggle.test.tsx`, MSW)

```tsx
it("is hidden when PR_PREVIEWS is off", () => { });
it("shows the current state from the project", () => { /* prPreviews "ON" -> switch checked */ });
it("turning it on sends PATCH with prPreviews ON", () => { /* request body { prPreviews: "ON" } */ });
it("is disabled without CONFIG_EDIT", () => { });
it("a 404 from the server shows the failure toast and leaves the switch as it was", () => { });
```

- [ ] **Step 2: Run it — expect FAIL**

  Run (from `frontend/`, Node 22): `pnpm vitest run src/features/project-settings/PrPreviewsToggle.test.tsx`

- [ ] **Step 3: Implement** `useSetPrPreviews` in `project-settings/api.ts`, `PrPreviewsToggle.tsx`, and mount it in `ProjectSettings.tsx` inside `<Feature flag="PR_PREVIEWS">`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `pnpm vitest run src/features/project-settings`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): PR previews toggle in project settings"`

### Task 2: Preview and scheduled labels on runs
- [ ] **Step 1: Write the failing test** (`list.test.tsx`, `run.test.tsx`)

```tsx
it("a PR_PREVIEW row shows 'PR #42 preview' linked to the PR", () => { });
it("a SCHEDULE row shows 'Scheduled' as its trigger", () => { });
it("a preview run's header has no 'Open pull request' link", () => { });
it("a preview run has no Rerun action", () => { });
it("a MANUAL run is unchanged: Rerun present, PR link present when prUrl is set", () => { });
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `pnpm vitest run src/features/runs src/features/run`

- [ ] **Step 3: Implement**: `PreviewBadge.tsx`; extend `RUN_TRIGGERS` in `runs/schemas.ts` and `TRIGGER_LABEL` in `project-overview/format.ts`; add the cell rendering in `RunsTable.tsx`; in `RunHeader.tsx` and `RunActions.tsx` branch on `run.trigger === "PR_PREVIEW"`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `pnpm vitest run src/features/runs src/features/run src/features/project-overview`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): preview badge and scheduled label on run lists and run page"`

---

## Done when

- [ ] All tasks above are committed on `ticket/prv-03`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. Run the frontend suite with Node 22 (`nvm use 22.23.2`), not Node 20.
- [ ] The feature is off by default behind `PR_PREVIEWS` and on when the flag is on. With the flag off the UI is the same as v1 apart from the new trigger labels.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start.
