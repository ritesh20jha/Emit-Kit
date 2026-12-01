# PRV-03 · Web: PR previews setting + preview runs

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Show the PR previews toggle in project settings, a `PR #n preview` badge linked to the PR on preview runs (runs list and run page), hide the Rerun action for preview runs, and offer Schedule and PR preview as trigger filters (labels from RUN-06's `TRIGGER_LABEL`: "Schedule", "PR preview").

**Lane:** WEB · **Depends on:** [PRV-01](PRV-01-pr-preview-trigger.md) · **Size budget:** ~350 changed lines (hard limit 1000) · **Branch:** `ticket/prv-03`

**Spec:** v2 §5.2, §10 · **Flag:** `PR_PREVIEWS`

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files
- Create: `frontend/src/features/project-settings/PrPreviewsToggle.tsx`
- Create: `frontend/src/features/project-settings/PrPreviewsToggle.test.tsx`
- Create: `frontend/src/features/runs/PreviewBadge.tsx` (shows `PR #n preview`, linked to the PR; exports `githubPullUrl`)
- Modify: `frontend/src/features/project-settings/ProjectSettings.tsx` (mounts the toggle in the `SettingsBody` of the General page, inside `<Feature flag="PR_PREVIEWS" orgId={project.orgId}>`). Do **not** touch the route file `routes/_app/projects/$id/settings.tsx`: SRC-09 may turn it into a layout route and move `ProjectSettings` to `settings/index.tsx`; the component is the General page either way, so this ticket works before or after SRC-09
- Modify: `frontend/src/features/project-settings/api.ts` (adds `useSetPrPreviews(projectId)`)
- Modify: `frontend/src/features/runs/RunsTable.tsx` (trigger cell: `PreviewBadge` for `PR_PREVIEW`; new prop `repoFullName`, so `COLUMNS` becomes `columnsFor(repoFullName)`)
- Modify: `frontend/src/features/runs/RunsPage.tsx` (passes `detail.repoFullName` to `RunsTable` and `detail.orgId` to `RunFilters`; SRC-08 and SCH-03 also edit this file, so rebase carefully)
- Modify: `frontend/src/features/runs/RunFilters.tsx` (the trigger options list `SCHEDULE` only with `SCHEDULES` on and `PR_PREVIEW` only with `PR_PREVIEWS` on; new prop `orgId`)
- Modify: `frontend/src/features/runs/schemas.ts` (**this ticket owns it**: `RUN_TRIGGERS` becomes `["MANUAL", "WEBHOOK", "RERUN", "SCHEDULE", "PR_PREVIEW"]`, so the two values parse from a bookmarked `?trigger=` and `RunFilters` can offer them. RUN-06 deliberately left the list alone, and SCH-03 does not touch it)
- No change to `frontend/src/features/project-overview/format.ts`: RUN-06 owns `TRIGGER_LABEL` (`SCHEDULE: "Schedule"`, `PR_PREVIEW: "PR preview"`); filter options and table cells use it as is. Add the two keys here only if RUN-06 has somehow not merged, with exactly those strings
- Modify: `frontend/src/features/project-overview/LastRunCard.tsx` (no Rerun button when the newest run is a preview)
- Modify: `frontend/src/features/run/RunPage.tsx` (passes `repoFullName` to `RunHeader`), `RunHeader.tsx` (preview badge in the Pull request cell), `RunActions.tsx` (no Rerun for preview runs)
- Test: `frontend/src/features/runs/list.test.tsx` (add cases), `frontend/src/features/run/run.test.tsx` (add cases), `frontend/src/features/project-settings/settings.test.tsx` (one case)

## Interfaces
- **Consumes:**
  - From PRV-01 (REST and generated client): `ProjectDetail.prPreviews: "OFF" | "ON"`; `PATCH /api/v1/projects/{id}/settings` with `{ prPreviews }` → 200 `ProjectDetail` (404 when `PR_PREVIEWS` is off for the org, 403 without `CONFIG_EDIT`).
  - From RUN-06 (generated client): `RunSummary` and `RunDetail` fields `trigger` (now `"MANUAL" | "WEBHOOK" | "RERUN" | "SCHEDULE" | "PR_PREVIEW"`), `previewPrNumber` (`number | null`), `sourceRef`. RUN-06 adds `SCHEDULE: "Schedule"` and `PR_PREVIEW: "PR preview"` to `TRIGGER_LABEL: Record<RunTrigger, string>` in `project-overview/format.ts`; this ticket reads them and does not edit that file.
  - **A preview run has no `prUrl` or `prNumber`** (it opens no pull request). The PR being previewed is `previewPrNumber` on the project's own repository, so the link is built: `https://github.com/{repoFullName}/pull/{previewPrNumber}`. `repoFullName` comes from `ProjectDetail` (the Runs page and `RunLayout` already hold it).
  - Existing: `usePermission("CONFIG_EDIT", orgId)`, `useFeature(flag, orgId)` and `<Feature flag orgId>` from `@/lib/features` (FLAG-01; always pass the org), `ui/Switch`, `ui/Badge`, `toast`, `failureFeedback`, `toAppError`, and the `useRegisterWebhook` pattern in `project-settings/api.ts`.
- **Produces:**
  - `PrPreviewsToggle({ project }: { project: ProjectDetail })`: a `Switch` labelled "PR previews" with the help text "Generate a preview for pull requests that change a spec file. Previews never commit." The switch state is `project.prPreviews === "ON"`. Not optimistic: it follows the cached project, which the mutation updates on success. Disabled while the request runs and without `CONFIG_EDIT`.
  - `useSetPrPreviews(projectId: string)`: `PATCH /projects/{id}/settings` with `{ prPreviews: "ON" | "OFF" }`; on success it writes the returned project into `qk.projects.one(projectId)`, as `useRegisterWebhook` does; on error `toast.error(failureFeedback(error))`.
  - `githubPullUrl(repoFullName: string, prNumber: number): string` and `PreviewBadge({ previewPrNumber, repoFullName }: { previewPrNumber: number; repoFullName: string })`: a link (`target="_blank"`, `rel="noreferrer"`) whose text is `PR #{n} preview`, accessible name `Pull request #{n} preview`.
  - Trigger labels: `RunsTable` shows `PreviewBadge` for `PR_PREVIEW` (when `previewPrNumber` is null, the plain label "PR preview"), `TRIGGER_LABEL.SCHEDULE` ("Schedule") for `SCHEDULE`, and the existing labels for the rest. The labels are not behind a flag: a run with that trigger only exists because the feature ran.
  - `RunHeader`: for `PR_PREVIEW`, the "Pull request" fact shows the `PreviewBadge` instead of "—".
  - `RunActions` and `LastRunCard` for a `PR_PREVIEW` run: no Rerun (a rerun is a `RERUN` dry run with no head sha, so it would not repeat the preview). Cancel stays. The run page has no commit or "Open pull request" action today, so nothing else is hidden.
  - `RUN_TRIGGERS` (`runs/schemas.ts`) lists all five triggers; `parseRunSearch` accepts `SCHEDULE` and `PR_PREVIEW` and still returns `undefined` for an unknown value. `RunFilters` builds its options from `RUN_TRIGGERS` with `TRIGGER_LABEL[trigger]` as the label, then drops `SCHEDULE` when `SCHEDULES` is off and `PR_PREVIEW` when `PR_PREVIEWS` is off.
  - Trigger filter: with both flags off, the options are exactly v1's (All, Manual, Webhook, Rerun).

## Tasks

### Task 1: PR previews toggle in project settings
- [ ] **Step 1: Write the failing test** (`PrPreviewsToggle.test.tsx`, MSW; one case in `settings.test.tsx` through `renderRoute("/projects/p1/settings")`)

```tsx
it("is hidden when PR_PREVIEWS is off for the org", () => { });             // settings page: no "PR previews" switch
it("is shown when PR_PREVIEWS is on for the project's org", () => { });    // /me?orgId=<project.orgId> returns features ["PR_PREVIEWS"]
it("shows the current state from the project", () => { /* prPreviews "ON" -> switch checked */ });
it("turning it on sends PATCH with prPreviews ON and shows it on", () => { /* body { prPreviews: "ON" }; response project has "ON" */ });
it("turning it off sends prPreviews OFF", () => { });
it("is disabled without CONFIG_EDIT", () => { });
it("a 404 from the server shows the failure toast and leaves the switch as it was", () => { });
```

- [ ] **Step 2: Run it — expect FAIL**

  Run (from `frontend/`, Node 22): `pnpm vitest run src/features/project-settings`

- [ ] **Step 3: Implement** `useSetPrPreviews` in `project-settings/api.ts`, `PrPreviewsToggle.tsx`, and mount it in `ProjectSettings.tsx`'s `SettingsBody` between the Webhook and Output panels, inside `<Feature flag="PR_PREVIEWS" orgId={project.orgId}>`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `pnpm vitest run src/features/project-settings`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): PR previews toggle in project settings"`

### Task 2: Preview and scheduled labels on runs
- [ ] **Step 1: Write the failing test** (`list.test.tsx`, `run.test.tsx`)

```tsx
it("a PR_PREVIEW row shows 'PR #42 preview' linked to github.com/acme/petstore/pull/42", () => { });
it("a PR_PREVIEW row with a null previewPrNumber shows the plain label", () => { });
it("a SCHEDULE row shows 'Schedule' as its trigger", () => { });
it("the trigger filter lists only the v1 triggers when both flags are off", () => { });
it("the trigger filter lists Schedule with SCHEDULES on and PR preview with PR_PREVIEWS on", () => { }); // labels equal TRIGGER_LABEL.SCHEDULE and TRIGGER_LABEL.PR_PREVIEW
it("RUN_TRIGGERS has the five triggers and parseRunSearch keeps SCHEDULE and PR_PREVIEW but drops an unknown value", () => {
  expect(RUN_TRIGGERS).toEqual(["MANUAL", "WEBHOOK", "RERUN", "SCHEDULE", "PR_PREVIEW"]);
  expect(parseRunSearch({ trigger: "PR_PREVIEW" }).trigger).toBe("PR_PREVIEW");
  expect(parseRunSearch({ trigger: "SCHEDULE" }).trigger).toBe("SCHEDULE");
  expect(parseRunSearch({ trigger: "NOPE" }).trigger).toBeUndefined();
});
it("?trigger=PR_PREVIEW filters the request", () => { });
it("a preview run's header shows the PR badge in the Pull request fact", () => { });
it("a preview run has no Rerun action but keeps Cancel while active", () => { });
it("a MANUAL run is unchanged: Rerun present, 'View pull request' present when prUrl is set", () => { });
it("the last-run card hides Rerun when the newest run is a preview", () => { });
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `pnpm vitest run src/features/runs src/features/run src/features/project-overview`

- [ ] **Step 3: Implement**: `PreviewBadge.tsx` and `githubPullUrl`; extend `RUN_TRIGGERS` in `runs/schemas.ts` (not `TRIGGER_LABEL`, which RUN-06 owns); `RunsTable` takes `repoFullName` and builds its columns from it; `RunsPage` passes `detail.repoFullName` and `detail.orgId`; `RunFilters` filters its trigger options with `useFeature`; in `RunPage.tsx` pass `repoFullName` to `RunHeader`; in `RunHeader.tsx` and `RunActions.tsx` branch on `run.trigger === "PR_PREVIEW"`; in `LastRunCard.tsx` skip the Rerun button for a preview.

- [ ] **Step 4: Run it — expect PASS**

  Run: `pnpm vitest run src/features/runs src/features/run src/features/project-overview`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): preview badge and scheduled label on run lists and run page"`

---

## Done when

- [ ] All tasks above are committed on `ticket/prv-03`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines), frontend lint and typecheck, and the v1 suite. Run the frontend suite with Node 22 (`nvm use 22.23.2`), not Node 20.
- [ ] The feature is off by default behind `PR_PREVIEWS`: the toggle and the trigger filter option are hidden when it is off, and with every flag off the UI is the same as v1.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start.
