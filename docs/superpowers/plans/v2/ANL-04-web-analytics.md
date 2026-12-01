# ANL-04 · Web: analytics dashboard

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add `/orgs/$orgId/analytics`, with a project filter and a 7, 30 or 90 day range kept in the URL, and the seven charts of v2 §8 built on `ChartCard`.

**Lane:** WEB · **Depends on:** [ANL-02](ANL-02-analytics-rollup-api.md), [ANL-03](ANL-03-chart-card.md), [SHELL-01](SHELL-01-v2-navigation-shell.md) · **Size budget:** ~750 changed lines (hard limit 1000) · **Branch:** `ticket/anl-04`

**Spec:** v2 §8 Run analytics (the seven charts), v2 §10 (`/orgs/$orgId/analytics`, project and date-range filters in the URL)

**Flag:** `ANALYTICS` · the route renders the 404 page when the flag is off for the org. The sidebar entry from SHELL-01 is hidden by the same flag.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `frontend/src/routes/_app/orgs/$orgId/analytics.tsx` (route, ≤ 150 lines)
- Create: `frontend/src/features/analytics/AnalyticsPage.tsx`
- Create: `frontend/src/features/analytics/AnalyticsFilters.tsx` (project `Select` and 7/30/90 range toggle)
- Create: `frontend/src/features/analytics/api.ts` (`analyticsQuery`)
- Create: `frontend/src/features/analytics/range.ts` (search params, UTC date math)
- Create: `frontend/src/features/analytics/charts/RunsByStatusChart.tsx`, `SuccessRateChart.tsx`, `DurationChart.tsx`, `StepDurationChart.tsx`, `FailureCodesChart.tsx`, `BreakingChangesChart.tsx`, `VersionsReleasedChart.tsx`
- Create: `frontend/src/features/analytics/index.ts`
- Modify: `frontend/src/lib/auth/permissions.ts` (add `ANALYTICS_VIEW` to the `Permission` type and to all three roles, copied from the backend table)
- Modify: `frontend/src/lib/api/queryKeys.ts` (add `analytics` keys)
- Create: `frontend/src/test/msw/handlers/analytics.ts`
- Test: `frontend/src/features/analytics/AnalyticsPage.test.tsx`
- Test: `frontend/src/features/analytics/range.test.ts`
- Test: `frontend/src/routes/_app/orgs/$orgId/analytics.test.tsx`
- Test: `frontend/src/lib/auth/permissions.test.tsx` (extend: every role has `ANALYTICS_VIEW`)

## Interfaces

- **Consumes:**
  - `GET /api/v1/orgs/{orgId}/analytics?projectId&from&to` (ANL-02): the JSON in ANL-02 **Produces**, from the generated client `frontend/src/lib/api/generated/schema.d.ts`.
  - `ChartCard`, `ChartCardState`, `ChartTableColumn`, `seriesColors`, `seriesColor`, `runStatusColor` from `@/ui` (ANL-03).
  - From `@/lib/features` (FLAG-01): `featuresQueryOptions(orgId)` (exported from `queries.ts`; key `qk.features(orgId)`, resolves to `FeatureFlag[]`), used by the route guard; `useFeature`, `Feature`, `FeatureFlag`.
  - `usePermission` from `@/lib/auth/permissions`; `meQuery` from `@/lib/auth/session`.
  - `projectsQuery(orgId, search)` from `@/features/projects/api.ts` for the project list.
  - `NoAccessState`, `EmptyState`, `Select`, `SelectOption`, `Button`, `PageHeader`, `Skeleton` from `@/ui`.
  - `qk` from `@/lib/api/queryKeys`; `toAppError` from `@/lib/api/appError`; `api` from `@/lib/api/client`.
  - The sidebar entry (`BarChart3`, `/orgs/$orgId/analytics`, flag `ANALYTICS`) from SHELL-01. This ticket does not add it.
- **Produces:**
  - Route `/orgs/$orgId/analytics`. Search params, validated by `validateSearch`:
    - `range`: `7 | 30 | 90`, default `30`. Any other value falls back to `30`.
    - `projectId`: optional string. Absent means all projects.
    - Changing either writes the search params (`navigate({ search })`), so a reload or a shared link keeps the view.
  - `range.ts`: `rangeDates(range, today: Date): { from: string; to: string }` returns ISO dates `YYYY-MM-DD` in UTC, with `to = today` and `from = today - (range - 1) days`. The window is inclusive and matches the backend's day buckets.
  - `analyticsQuery(orgId, { projectId, from, to })`: `queryOptions` on `qk.analytics.report(orgId, projectId ?? "all", from, to)`.
  - The route guard uses FLAG-01's exported `featuresQueryOptions(orgId)`. This ticket defines no gate query of its own.
  - Query keys in `qk`: `analytics: { report: (orgId, projectId, from, to) => ["orgs", orgId, "analytics", projectId, from, to] }`.
  - Page behaviour per data view:
    - Flag off or no permission: the route guard throws `notFound()` when the flag is off. `NoAccessState` when the user is not a member (`usePermission` false).
    - Loading: `Skeleton` in each chart slot.
    - Error: `ChartCard` `state="error"` with the error and a retry.
    - Empty: `ChartCard` `state="empty"` when the range has no runs at all. `emptyMessage` "No runs in this range."
    - Ready: the chart with its table toggle.
  - Charts (all use `ChartCard`, with `table` rows built from the same `days` array):
    1. Runs per day, stacked by status: `BarChart` stacked, one `Bar` per status present in the data, colour `runStatusColor(status)`.
    2. Success rate: `LineChart` of `successRate * 100`, percent axis, `connectNulls={false}` so days without runs show a gap.
    3. Run duration: `LineChart` with `p50Ms` and `p95Ms` (seconds on the axis), series colours `seriesColor(0)` and `seriesColor(1)`.
    4. Duration per step: stacked `BarChart` of `stepP95Ms` for each step, colour `seriesColor(index)`.
    5. Top failure codes: horizontal `BarChart` of `topFailureCodes` (not per day), colour `runStatusColor("FAILED")`. Empty when the list is empty.
    6. Breaking changes over time: `BarChart` of `breakingCount` per day.
    7. Versions released: `BarChart` of `versionsReleased` per day.
  - Every chart's accessible table lists the same values as its chart, one row per day (or per code). Numbers are shown with `tabular-nums`. Null values show as "–".

## Tasks

### Task 1: Route, range and permission

- [ ] **Step 1: Write the failing test**

```tsx
// frontend/src/features/analytics/range.test.ts
import { describe, expect, it } from "vitest";
import { rangeDates } from "./range";

describe("rangeDates", () => {
  it("30 days ending today UTC, inclusive", () => {
    expect(rangeDates(30, new Date("2026-11-29T10:00:00Z"))).toEqual({ from: "2026-10-31", to: "2026-11-29" });
  });
  it("7 days is today plus six earlier days", () => {
    expect(rangeDates(7, new Date("2026-11-29T23:59:59Z"))).toEqual({ from: "2026-11-23", to: "2026-11-29" });
  });
});
```

```tsx
// frontend/src/routes/_app/orgs/$orgId/analytics.test.tsx
it("renders the 404 page when ANALYTICS is off for the org", async () => {
  renderRoute("/orgs/org1/analytics", { me: { ...defaultMe, orgs: [org1Admin], features: [] } });
  expect(await screen.findByRole("heading", { name: /not found/i })).toBeInTheDocument();
});
it("renders the page when ANALYTICS is on for the org", async () => {
  // MSW /me?orgId=org1 returns features ["ANALYTICS"]
  expect(await screen.findByRole("heading", { name: "Analytics" })).toBeInTheDocument();
});
it("falls back to range 30 for an unknown range value", async () => {
  renderRoute("/orgs/org1/analytics?range=14", { me: { ...defaultMe, orgs: [org1Admin] } });
  expect(await screen.findByRole("radio", { name: "30 days" })).toBeChecked();
});
it("shows NoAccessState for a non-member", async () => {
  renderRoute("/orgs/org2/analytics", { me: { ...defaultMe, orgs: [org1Admin] } });
  expect(await screen.findByText(/no access/i)).toBeInTheDocument();
});
```

```tsx
// frontend/src/lib/auth/permissions.test.tsx (extend)
it("every role has ANALYTICS_VIEW", () => {
  expect(ROLE_PERMISSIONS.ADMIN).toContain("ANALYTICS_VIEW");
  expect(ROLE_PERMISSIONS.EDITOR).toContain("ANALYTICS_VIEW");
  expect(ROLE_PERMISSIONS.VIEWER).toContain("ANALYTICS_VIEW");
});
```

  `ROLE_PERMISSIONS` is not exported today. Test it through `usePermission` with the role of each member, or export it for the test. Pick the one that fits the file's existing tests.

- [ ] **Step 2: Run it — expect FAIL**

Run (from `frontend/`, Node 22): `pnpm vitest run src/features/analytics/range.test.ts src/routes/_app/orgs src/lib/auth/permissions.test.tsx`

- [ ] **Step 3: Implement**

  - `permissions.ts`: add `"ANALYTICS_VIEW"` to the `Permission` union and to the `ADMIN`, `EDITOR` and `VIEWER` arrays. Keep the comment that says it is copied from the backend table.
  - `range.ts`: `rangeDates` as in **Produces**, computed in UTC with `Date.UTC` and `toISOString().slice(0, 10)`. Also `parseRange(value: unknown): 7 | 30 | 90` and `validateSearch`.
  - `analytics.tsx` route: `createFileRoute("/_app/orgs/$orgId/analytics")({ validateSearch, beforeLoad: async ({ context, params }) => { const features = await context.queryClient.ensureQueryData(featuresQueryOptions(params.orgId)); if (!features.includes("ANALYTICS")) throw notFound(); }, component: AnalyticsRoute })`. `AnalyticsRoute` reads the search params and renders `<AnalyticsPage orgId range projectId />`. Keep the file under 150 lines.
  - `AnalyticsPage` shows `NoAccessState` when `usePermission("ANALYTICS_VIEW", orgId)` is false.

- [ ] **Step 4: Run it — expect PASS**

Run: `pnpm vitest run src/features/analytics/range.test.ts src/routes/_app/orgs src/lib/auth/permissions.test.tsx`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): analytics route, range search param and permission"`

### Task 2: Filters and the data query

- [ ] **Step 1: Write the failing test**

```tsx
// frontend/src/features/analytics/AnalyticsPage.test.tsx
it("changing the range updates the URL and refetches with the new from date", async () => {
  // MSW records the from/to query params of GET /api/v1/orgs/org1/analytics
  await userEvent.click(await screen.findByRole("radio", { name: "90 days" }));
  expect(router.state.location.search).toMatchObject({ range: 90 });
  expect(lastAnalyticsRequest.searchParams.get("from")).toBe(rangeDates(90, new Date()).from);
});
it("project filter sends projectId and writes it to the URL", async () => {
  await userEvent.click(await screen.findByRole("combobox", { name: "Project" }));
  await userEvent.click(await screen.findByRole("option", { name: "acme-petstore" }));
  expect(router.state.location.search).toMatchObject({ projectId: "01JPROJ1" });
  expect(lastAnalyticsRequest.searchParams.get("projectId")).toBe("01JPROJ1");
});
it("all projects omits projectId", () => {
  // no projectId in the URL -> query string has no projectId
});
```

- [ ] **Step 2: Run it — expect FAIL**

Run: `pnpm vitest run src/features/analytics/AnalyticsPage.test.tsx`

- [ ] **Step 3: Implement**

  - `api.ts`: `analyticsQuery` calls `api.GET("/orgs/{orgId}/analytics", { params: { path: { orgId }, query: { projectId, from, to } } })`, and throws `toAppError` on failure.
  - `AnalyticsFilters`: a `Select` labelled "Project" with an option "All projects" (value `""`) and one option per project from `projectsQuery(orgId, {})`. A segmented control for 7, 30 and 90 days, using radio inputs named "7 days", "30 days", "90 days". Both write search params through the route's `navigate`.

- [ ] **Step 4: Run it — expect PASS**

Run: `pnpm vitest run src/features/analytics/AnalyticsPage.test.tsx`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): analytics project and range filters in the URL"`

### Task 3: The seven charts

- [ ] **Step 1: Write the failing test**

```tsx
// AnalyticsPage.test.tsx
it("renders seven chart cards with their titles", async () => {
  for (const title of [
    "Runs per day",
    "Success rate",
    "Run duration",
    "Duration per step",
    "Top failure codes",
    "Breaking changes",
    "Versions released",
  ]) {
    expect(await screen.findByRole("heading", { name: title })).toBeInTheDocument();
  }
});
it("shows the empty state when the range has no runs", async () => {
  // MSW: every day has runs 0
  expect(await screen.findAllByText("No runs in this range.")).toHaveLength(7);   // every card, including top failure codes
});
it("success rate table shows a dash for days without runs", async () => {
  await userEvent.click((await screen.findAllByRole("button", { name: "Show as table" }))[1]);
  expect(screen.getByRole("cell", { name: "–" })).toBeInTheDocument();
});
it("failure codes card is empty when runs exist but none failed", async () => {
  // days have runs, topFailureCodes [] -> only the Top failure codes card shows the empty message; the other six are ready
});
it("a 500 on the report shows an error with retry in every chart card", async () => {
  expect(await screen.findAllByRole("button", { name: "Retry" })).toHaveLength(7);
});
it("runs per day table has one row per day in the range", async () => {
  // range 7 -> 7 rows plus header
});
```

- [ ] **Step 2: Run it — expect FAIL**

Run: `pnpm vitest run src/features/analytics/AnalyticsPage.test.tsx`

- [ ] **Step 3: Implement**

  - Each chart component takes `days: AnalyticsDay[]` (or `topFailureCodes`) and returns a `ChartCard` with `state` derived by the page: `loading` while the query is pending, `error` when it failed, `empty` when `days.every(d => d.runs === 0)` (for the failure chart, when `topFailureCodes.length === 0`), otherwise `ready`.
  - Each chart sets `ResponsiveContainer width="100%" height="100%"` inside the `chart` prop. Set axis and tooltip colours with the tokens (`var(--color-fg-muted)`, `var(--color-border)`), not palette classes.
  - Format the `day` label from the ISO string itself (`2026-11-27` → `Nov 27`), never through `new Date(...)` in the local zone, so a viewer west of UTC does not see the day shifted. Use `Legend` only for multi-series charts. The `table` prop for each chart: columns `day` (formatted as `MMM d`), then one column per series. Pass a `format` for percent and seconds.
  - `StepDurationChart` takes its steps from the union of `stepP95Ms` keys in the range, in `StepName` order (`FETCH_SPEC` ... `FINALIZE`).
  - `AnalyticsPage` renders the seven cards in a responsive grid: one column on phones, two on wide screens. Each card is one grid cell (no horizontal page scroll).

- [ ] **Step 4: Run it — expect PASS**

Run: `pnpm vitest run src/features/analytics/AnalyticsPage.test.tsx`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): seven analytics charts on ChartCard"`

---

## Done when

- [ ] All tasks above are committed on `ticket/anl-04`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines), `pnpm lint`, `pnpm build` and the v1 suite.
- [ ] With the `ANALYTICS` flag off the page is a 404; with it on and a member signed in, all seven charts render in light and dark, and each has a working "Show as table" view.
- [ ] The range and project filter live in the URL and survive a reload.
- [ ] No raw palette classes in feature code; the route file is ≤ 150 lines.
- [ ] PR description lists what this ticket **Produces** so E2E-02 can start (the route, the search params, the seven chart titles, the query keys).
