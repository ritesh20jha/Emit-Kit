# SCH-03 · Web: Schedule panel + CronBuilder

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a Schedule panel to the Runs tab for the selected spec source, with a reusable `CronBuilder` in `frontend/src/ui/`, a next-five-fire-times preview and the enable and skip-if-unchanged controls.

**Lane:** WEB · **Depends on:** [SCH-01](SCH-01-schedules-api.md), [SRC-08](SRC-08-web-source-switcher.md) · **Size budget:** ~700 changed lines (hard limit 1000) · **Branch:** `ticket/sch-03`

**Spec:** v2 §5.1 UI, §10 (`/projects/$id/runs`) · **Flag:** `SCHEDULES`

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files
- Create: `frontend/src/ui/CronBuilder.tsx` (presets, custom expression, timezone select)
- Create: `frontend/src/ui/CronBuilder.stories.tsx`
- Create: `frontend/src/ui/CronBuilder.test.tsx`
- Create: `frontend/src/features/runs/schedule/cron.ts` (pure: preset → cron, expression check, timezone list)
- Create: `frontend/src/features/runs/schedule/api.ts` (TanStack Query hooks for the four endpoints)
- Create: `frontend/src/features/runs/schedule/SchedulePanel.tsx`
- Create: `frontend/src/features/runs/schedule/SchedulePanel.test.tsx` (MSW)
- Create: `frontend/src/features/runs/schedule/cron.test.ts`
- Modify: `frontend/src/features/runs/RunsPage.tsx` (mounts the panel above the runs table, inside `<Feature flag="SCHEDULES">`)
- Modify: `frontend/src/features/runs/index.ts` (export nothing new unless a test needs it)
- Modify: `frontend/src/ui/index.ts` (export `CronBuilder`)

## Interfaces
- **Consumes:**
  - From SCH-01 (REST, generated client in `frontend/src/lib/api/generated/`):
    - `GET /api/v1/spec-sources/{sid}/schedule` → `ScheduleResponse`; 404 means "no schedule yet" and is not an error state.
    - `PUT /api/v1/spec-sources/{sid}/schedule` with `ScheduleRequest` `{ cron, timezone, enabled, skipIfUnchanged }` → `ScheduleResponse`.
    - `DELETE /api/v1/spec-sources/{sid}/schedule` → 204.
    - `GET /api/v1/schedules/preview?cron=&timezone=` → `{ fireTimes: string[] }` (5 entries).
  - From SRC-08: the selected source (its `id`, `slug` and `kind`), read from the `?source=` URL search param. Use the hook SRC-08 exports for this. If SRC-08 names it differently, use SRC-08's name and say so in the PR.
  - From FLAG-01: `<Feature flag="SCHEDULES">` and `useFeature`.
  - From the existing UI kit: `Select`, `Switch`, `Checkbox`, `Input`, `Button`, `FormField`, `Skeleton`, `ErrorState`, `EmptyState`, `ConfirmDialog`, `toast`.
  - `debounce` helper in `frontend/src/features/new-project/debounce.ts`. Reuse it; do not copy it.
- **Produces:**
  - `CronBuilder` (`frontend/src/ui/CronBuilder.tsx`), props:
    ```ts
    export type CronPreset = "hourly" | "daily" | "weekly" | "custom";
    export interface CronBuilderValue { preset: CronPreset; cron: string; timezone: string; }
    export interface CronBuilderProps {
      value: CronBuilderValue;
      onChange: (next: CronBuilderValue) => void;
      timezones?: string[];        // default: Intl.supportedValuesOf("timeZone") with a fallback to [browser zone]
      error?: string;              // shown under the custom expression field
      disabled?: boolean;
    }
    ```
    `preset` decides the expression: `hourly` → `0 * * * *`; `daily` → `0 9 * * *`; `weekly` → `0 9 * * 1` (Monday 09:00). `custom` edits the free-text 5-field expression.
  - `cron.ts`: `presetToCron(preset: Exclude<CronPreset,"custom">): string`, `browserTimezone(): string`, `timezoneOptions(): string[]`.
  - `SchedulePanel` props: `{ sourceId: string; sourceSlug: string }`. Renders:
    - Loading: `Skeleton`.
    - Error (anything other than 404): `ErrorState` with retry.
    - No schedule: `EmptyState` "No schedule for {sourceSlug}" and a "Set up schedule" button that opens the form with defaults (`daily`, browser timezone, enabled on save).
    - Data: enable `Switch`, `CronBuilder`, skip-if-unchanged `Checkbox` (default checked), "Next runs" list of the 5 fire times in the browser's local zone (from the preview endpoint, debounced 300 ms after the last edit), "Save" button (PUT), "Remove schedule" button (`ConfirmDialog`, then DELETE).
  - Query keys: `["schedule", sourceId]` for the GET; `["schedule-preview", cron, timezone]` for the preview. Mutations invalidate the GET key.
  - Panel visibility: rendered only when `useFeature("SCHEDULES")` is true. The Runs tab itself is unchanged when the flag is off.

## Tasks

### Task 1: Pure cron helpers
- [ ] **Step 1: Write the failing test** (`cron.test.ts`)

```ts
it("maps presets to 5-field expressions", () => {
  expect(presetToCron("hourly")).toBe("0 * * * *");
  expect(presetToCron("daily")).toBe("0 9 * * *");
  expect(presetToCron("weekly")).toBe("0 9 * * 1");
});
it("timezone options include the browser zone", () => {
  expect(timezoneOptions()).toContain(browserTimezone());
});
```

- [ ] **Step 2: Run it — expect FAIL**

  Run (from `frontend/`, Node 22): `pnpm vitest run src/features/runs/schedule/cron.test.ts`

- [ ] **Step 3: Implement** `cron.ts`. `timezoneOptions` uses `Intl.supportedValuesOf("timeZone")` inside try/catch and falls back to `[browserTimezone()]`. `browserTimezone` returns `Intl.DateTimeFormat().resolvedOptions().timeZone`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `pnpm vitest run src/features/runs/schedule/cron.test.ts`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): cron presets and timezone helpers for schedules"`

### Task 2: CronBuilder component
- [ ] **Step 1: Write the failing test** (`CronBuilder.test.tsx`, Testing Library)

```tsx
it("choosing daily sets the expression to 0 9 * * *", async () => { /* select preset "daily" -> onChange called with cron "0 9 * * *" */ });
it("editing the custom expression calls onChange with preset custom", () => { /* type "0 8 * * 1-5" -> preset "custom" */ });
it("shows the error text under the expression", () => { /* error="a schedule runs at most once an hour" visible */ });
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
it("a server error shows the error state with retry", () => { });
it("Set up and save sends PUT with cron 0 9 * * * and skipIfUnchanged true", () => {
  // body: { cron: "0 9 * * *", timezone: <browserTimezone()>, enabled: true, skipIfUnchanged: true }
});
it("editing the expression fetches the preview after the debounce and lists 5 times", () => { });
it("a 400 from PUT shows the server message under the expression", () => { });
it("Remove schedule asks for confirmation, then sends DELETE", () => { });
it("with the SCHEDULES flag off the panel is not rendered", () => { });
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `pnpm vitest run src/features/runs/schedule/SchedulePanel.test.tsx`

- [ ] **Step 3: Implement** `api.ts` (hooks `useSchedule(sourceId)`, `useSaveSchedule(sourceId)`, `useRemoveSchedule(sourceId)`, `useSchedulePreview(cron, timezone)`), using `api` from `@/lib/api/client` and `failureFeedback` / `toAppError` as the existing `project-settings/api.ts` does. The GET maps 404 to `null` instead of throwing. `SchedulePanel.tsx` implements the states above. `RunsPage.tsx` mounts `<Feature flag="SCHEDULES"><SchedulePanel sourceId={…} sourceSlug={…} /></Feature>` above the table, using the source from SRC-08.

- [ ] **Step 4: Run it — expect PASS**

  Run: `pnpm vitest run src/features/runs`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): schedule panel on the runs tab behind SCHEDULES"`

---

## Done when

- [ ] All tasks above are committed on `ticket/sch-03`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. Run the frontend suite with Node 22 (`nvm use 22.23.2`), not Node 20.
- [ ] The feature is off by default behind `SCHEDULES` and on when the flag is on (the panel is hidden when the flag is off).
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start.
