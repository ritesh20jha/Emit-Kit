# SCH-03 · Web: Schedule panel + CronBuilder

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a Schedule panel to the Runs tab for the selected spec source, with a reusable `CronBuilder` in `frontend/src/ui/`, a next-five-fire-times preview and the enable and skip-if-unchanged controls.

**Lane:** WEB · **Depends on:** [SCH-01](SCH-01-schedules-api.md), [SRC-08](SRC-08-web-source-switcher.md) · **Size budget:** ~700 changed lines (hard limit 1000) · **Branch:** `ticket/sch-03`

**Spec:** v2 §5.1 UI, §10 (`/projects/$id/runs`) · **Flag:** `SCHEDULES`

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files
- Create: `frontend/src/ui/CronBuilder.tsx` (presets, custom expression, timezone select), `CronBuilder.stories.tsx`, `CronBuilder.test.tsx`
- Create: `frontend/src/features/runs/schedule/cron.ts` (pure: preset ↔ cron, timezone list)
- Create: `frontend/src/features/runs/schedule/api.ts` (query options and mutations for the four endpoints)
- Create: `frontend/src/features/runs/schedule/SchedulePanel.tsx`
- Create: `frontend/src/features/runs/schedule/SchedulePanel.test.tsx` (MSW), `cron.test.ts`
- Create: `frontend/src/lib/utils/useDebouncedValue.ts` (moved from `features/new-project/debounce.ts`, which keeps `CHECK_DELAY_MS` and re-imports the hook; a feature may not import another feature's internals, so the hook moves to `lib/utils`)
- Modify: `frontend/src/features/new-project/debounce.ts` and its importers (import the moved hook)
- Modify: `frontend/src/features/runs/RunsPage.tsx` (mounts the panel above the runs table)
- Modify: `frontend/src/lib/api/queryKeys.ts` (adds `qk.schedules`)
- Modify: `frontend/src/ui/index.ts` (export `CronBuilder` and its types)

## Interfaces
- **Consumes:**
  - From [SCH-01](SCH-01-schedules-api.md) (generated client; all 404 when `SCHEDULES` is off for the org):
    - `GET /spec-sources/{sid}/schedule` → `ScheduleResponse {id, specSourceId, cron, timezone, enabled, skipIfUnchanged, lastFiredAt: string|null, nextFireAt, createdBy}`; **404 = "no schedule yet"**, not an error; 403 for a role without `CONFIG_EDIT`.
    - `PUT /spec-sources/{sid}/schedule` with `ScheduleRequest {cron, timezone, enabled, skipIfUnchanged}` → 200 `ScheduleResponse`; 400 `VALIDATION_FAILED` with `detail` such as `"a schedule runs at most once an hour"`.
    - `DELETE /spec-sources/{sid}/schedule` → 204.
    - `GET /schedules/preview?cron=&timezone=` → `{fireTimes: string[]}` (5 UTC instants); 400 on an invalid or too-frequent expression.
    - The server stores and returns `cron` in **6 fields** (`0 0 9 * * *` for the 5-field `0 9 * * *`). The client sends 5 fields.
  - From [SRC-08](SRC-08-web-source-switcher.md) (`@/features/spec-sources`): `selectedSourceSlug(search)` and `specSourcesQuery(projectId)` (`SpecSourceResponse[]` with `id`, `slug`, `kind`). `RunsPage` already receives the route `search` with `source` after SRC-08. The panel needs the source **id**: `id = sources.find(s => s.slug === slug)?.id`. `GET /projects/{id}/spec-sources` is **ungated** (SRC-02): with `MULTI_SPEC` off it returns only the default source, so the id of the `default` source (the only slug `selectedSourceSlug` yields then) resolves either way. The panel therefore needs only the `SCHEDULES` flag; `MULTI_SPEC` only decides whether more than one source exists to switch between.
  - From FLAG-01: `useFeature("SCHEDULES", orgId)` (`@/lib/features`); always pass the project's `orgId`.
  - From `@/ui`: `Select`, `Switch`, `Checkbox`, `Input`, `Button`, `FormField`, `Skeleton`, `ErrorState`, `EmptyState`, `ConfirmDialog`, `toast`; `@/features/projects`: `Panel`; `@/lib/utils/dates`: `formatDate`; `@/lib/api/appError`: `toAppError`, `failureFeedback`, `AppError` (its `status` and `code`).
- **Produces:**
  - `CronBuilder` (`frontend/src/ui/CronBuilder.tsx`):
    ```ts
    export type CronPreset = "hourly" | "daily" | "weekly" | "custom";
    export interface CronBuilderValue { preset: CronPreset; cron: string; timezone: string; }
    export interface CronBuilderProps {
      value: CronBuilderValue;
      onChange: (next: CronBuilderValue) => void;
      timezones: string[];
      error?: string;              // shown under the expression field, linked with aria-describedby
      disabled?: boolean;
    }
    ```
    Presets: `hourly` → `0 * * * *`; `daily` → `0 9 * * *`; `weekly` → `0 9 * * 1` (Monday 09:00). Choosing a preset fills the expression; typing in the expression switches the preset to `custom`. `ui/` code may import only `lib/utils`, so the preset table lives in the component and `cron.ts` re-exports it.
  - `cron.ts`: `presetToCron(preset)`, `fromServerCron(cron6: string): {preset, cron}` (drops a leading `0` seconds field, then matches a preset, else `custom` with the 5-field text; a seconds field other than `0` keeps all 6 fields as `custom`), `browserTimezone()`, `timezoneOptions()` (`Intl.supportedValuesOf("timeZone")` in try/catch, falling back to `[browserTimezone()]`; always contains `"UTC"` and the browser zone).
  - `qk.schedules = { one: (sourceId) => ["spec-sources", sourceId, "schedule"], preview: (cron, timezone) => ["schedules", "preview", cron, timezone] }`.
  - `SchedulePanel({ sourceId, sourceSlug }: { sourceId: string; sourceSlug: string })`, inside a `Panel` titled "Schedule":
    - Loading: `Skeleton`.
    - 403: renders nothing (the Runs tab is visible to viewers; the schedule is a `CONFIG_EDIT` feature).
    - Other error: `ErrorState` with retry.
    - 404: `EmptyState` "No schedule for {sourceSlug}" with "Set up schedule", which opens the form with defaults (`daily`, browser timezone, enabled, skip-if-unchanged checked).
    - Data/form: enable `Switch`, `CronBuilder`, "Skip if the spec has not changed" `Checkbox`, "Next runs" list of the 5 preview times shown with `formatDate` in the browser's zone (preview fetched 300 ms after the last edit via `useDebouncedValue`; a preview 400 shows its `detail` as the `CronBuilder` error and disables Save), "Save" (PUT, toast "Schedule saved"), "Remove schedule" (`ConfirmDialog`, then DELETE, toast "Schedule removed"). "Last run" shows `lastFiredAt` when set.
    - A PUT 400 shows the server `detail` under the expression.
  - `RunsPage`: inside the `QueryBody` render, a child component calls `useFeature("SCHEDULES", detail.orgId)` and, when it is on and the source id is resolved from `specSourcesQuery`, renders `<SchedulePanel sourceId={id} sourceSlug={slug} />` above the filters. With `SCHEDULES` off the Runs tab is exactly as before (no request to the schedule endpoints, and the panel adds no spec-sources request; the list is fetched only when the flag is on). `MULTI_SPEC` is not checked here. A failed spec-sources request (for example a 404 during a flag flip) renders nothing instead of an error, because the Runs page owns its own error states.

## Tasks

### Task 1: Pure cron helpers
- [ ] **Step 1: Write the failing test** (`cron.test.ts`)

```ts
it("maps presets to 5-field expressions", () => {
  expect(presetToCron("hourly")).toBe("0 * * * *");
  expect(presetToCron("daily")).toBe("0 9 * * *");
  expect(presetToCron("weekly")).toBe("0 9 * * 1");
});
it("timezone options include the browser zone and UTC", () => {
  expect(timezoneOptions()).toEqual(expect.arrayContaining([browserTimezone(), "UTC"]));
});
it("maps the server's 6-field cron back to a preset", () => {
  expect(fromServerCron("0 0 9 * * *")).toEqual({ preset: "daily", cron: "0 9 * * *" });
  expect(fromServerCron("0 0 * * * *")).toEqual({ preset: "hourly", cron: "0 * * * *" });
  expect(fromServerCron("0 30 8 * * 1-5")).toEqual({ preset: "custom", cron: "30 8 * * 1-5" });
  expect(fromServerCron("15 0 9 * * *")).toEqual({ preset: "custom", cron: "15 0 9 * * *" });
});
```

- [ ] **Step 2: Run it — expect FAIL**

  Run (from `frontend/`, Node 22): `pnpm vitest run src/features/runs/schedule/cron.test.ts`

- [ ] **Step 3: Implement** `cron.ts` as in **Produces**. `browserTimezone` returns `Intl.DateTimeFormat().resolvedOptions().timeZone`. Also move `useDebouncedValue` to `lib/utils/useDebouncedValue.ts` and update `new-project` to import it (its tests must still pass).

- [ ] **Step 4: Run it — expect PASS**

  Run: `pnpm vitest run src/features/runs/schedule/cron.test.ts src/features/new-project`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): cron presets and timezone helpers for schedules"`

### Task 2: CronBuilder component
- [ ] **Step 1: Write the failing test** (`CronBuilder.test.tsx`, Testing Library)

```tsx
it("choosing daily sets the expression to 0 9 * * *", async () => { /* select preset "daily" -> onChange called with cron "0 9 * * *" */ });
it("editing the custom expression calls onChange with preset custom", () => { /* type "0 8 * * 1-5" -> preset "custom" */ });
it("shows the error text under the expression, linked by aria-describedby", () => { /* error="a schedule runs at most once an hour" */ });
it("disabled disables every control", () => { });
it("timezone select lists the provided timezones", () => { });
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `pnpm vitest run src/ui/CronBuilder.test.tsx`

- [ ] **Step 3: Implement** `CronBuilder.tsx` with the `ui/Select`, `ui/Input` and `ui/FormField` components. Add `CronBuilder.stories.tsx` (default, custom, with error) because `frontend/src/ui/` components need a story.

- [ ] **Step 4: Run it — expect PASS**

  Run: `pnpm vitest run src/ui/CronBuilder.test.tsx`

- [ ] **Step 5: Commit**: `git commit -m "feat(ui): CronBuilder with presets, custom expression and timezone"`

### Task 3: SchedulePanel with the four data states
- [ ] **Step 1: Write the failing test** (`SchedulePanel.test.tsx`, MSW handlers for the four endpoints)

```tsx
it("404 on GET shows the empty state, not an error", () => { });
it("403 on GET renders nothing", () => { });
it("existing 6-field schedule loads as the daily preset", () => { }); // GET cron "0 0 9 * * *" -> preset "daily" selected
it("a server error shows the error state with retry", () => { });
it("Set up and save sends PUT with cron 0 9 * * * and skipIfUnchanged true", () => {
  // body: { cron: "0 9 * * *", timezone: <browserTimezone()>, enabled: true, skipIfUnchanged: true }
});
it("editing the expression fetches the preview after the debounce and lists 5 times", () => { });
it("a 400 from PUT shows the server message under the expression", () => { });
it("Remove schedule asks for confirmation, then sends DELETE", () => { });
it("next runs are shown in the browser zone", () => { });
it("a preview 400 shows its detail and disables Save", () => { });
it("with the SCHEDULES flag off the panel is not rendered and no schedule request is sent", () => { });
it("with SCHEDULES on and MULTI_SPEC off the panel is rendered for the default source", () => { }); // list returns only [default]; GET /spec-sources/{defaultId}/schedule is sent
it("switching ?source= loads that source's schedule", () => { }); // GET /spec-sources/src2/schedule after selecting slug "billing"
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `pnpm vitest run src/features/runs/schedule/SchedulePanel.test.tsx`

- [ ] **Step 3: Implement** `api.ts`: `scheduleQuery(sourceId)` (maps a 404 to `null` instead of throwing; other errors `throw toAppError(response, error)`), `schedulePreviewQuery(cron, timezone)` (`enabled` only for a non-empty expression; no retry on 400), `useSaveSchedule(sourceId)` and `useRemoveSchedule(sourceId)` (both invalidate `qk.schedules.one(sourceId)`), using `api` from `@/lib/api/client` as `project-settings/api.ts` does. `SchedulePanel.tsx` implements the states in **Produces**. `RunsPage.tsx` mounts it as described there.

- [ ] **Step 4: Run it — expect PASS**

  Run: `pnpm vitest run src/features/runs`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): schedule panel on the runs tab behind SCHEDULES"`

---

## Done when

- [ ] All tasks above are committed on `ticket/sch-03`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. Run the frontend suite with Node 22 (`nvm use 22.23.2`), not Node 20.
- [ ] The feature is off by default behind `SCHEDULES` and on when the flag is on for the org (the panel is hidden and no schedule request is made when it is off). It does not need `MULTI_SPEC`: the read-only spec-sources list is ungated and returns the default source when `MULTI_SPEC` is off.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start.
