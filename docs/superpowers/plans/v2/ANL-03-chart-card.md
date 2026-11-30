# ANL-03 · Charts foundation: Recharts + ChartCard

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add Recharts and a `ChartCard` design-system component in `frontend/src/ui/` that gives every chart the four data states, an accessible "Show as table" view, and series colours taken from the design tokens.

**Lane:** UI · **Depends on:** — · **Size budget:** ~550 changed lines (hard limit 1000) · **Branch:** `ticket/anl-03`

**Spec:** v2 §10 (Charts, ChartCard), v2 §8 (chart list, consumed by ANL-04)

**Flag:** none. `ChartCard` is a presentational component with no route of its own. ANL-04 puts the charts behind `ANALYTICS`.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Modify: `frontend/package.json` (add `recharts`), `frontend/pnpm-lock.yaml` (lockfile, not counted)
- Create: `frontend/src/ui/ChartCard.tsx`
- Create: `frontend/src/ui/chartColors.ts`
- Create: `frontend/src/ui/ChartCard.stories.tsx`
- Create: `frontend/src/ui/ChartCard.test.tsx`
- Modify: `frontend/src/ui/index.ts` (export `ChartCard`, `ChartCardProps`, `chartColors`, `runStatusColor`)
- Test: `frontend/src/ui/ChartCard.test.tsx`

## Interfaces

- **Consumes:** `FeedbackError` from `frontend/src/ui/toast.ts` (type only); `ErrorState`, `EmptyState`, `Skeleton`, `Button` from `frontend/src/ui/`; `RunStatus` from `frontend/src/ui/StatusPill.tsx`; the design tokens in `frontend/src/ui/tokens.css` (`--color-accent`, `--color-status-*`, `--color-border`, `--color-fg-muted`, `--radius-card`).
- **Produces:**
  - Dependency: `"recharts": "3.10.1"`. Pinned exact. The newest release, 3.11.2, is less than two weeks old on the date this plan was written (2026-11-29), so it is not used. 3.10.1 is the newest release older than two weeks.
  - `ChartCard` props (exact):
    ```ts
    export type ChartCardState = "loading" | "empty" | "error" | "ready";

    export interface ChartTableColumn {
      key: string;
      label: string;
      /** Formats a cell value for display. Defaults to String(value), with null shown as an en dash. */
      format?: (value: number | string | null) => string;
    }

    export interface ChartCardProps {
      title: string;
      description?: string;
      state: ChartCardState;
      /** Required when state is "error". */
      error?: FeedbackError;
      /** Called by the Retry button in the error state. */
      onRetry?: () => void;
      /** Shown in the empty state. Defaults to "No data for this range." */
      emptyMessage?: string;
      /** The chart: a single Recharts <ResponsiveContainer> child. Rendered when state is "ready" and the table view is off. */
      chart: ReactNode;
      /** The same data as the chart, rendered as <table> when "Show as table" is on. */
      table: {
        caption: string;
        columns: ChartTableColumn[];
        rows: Array<Record<string, number | string | null>>;
      };
      /** Extra class for the outer card. */
      className?: string;
    }
    export function ChartCard(props: ChartCardProps): JSX.Element;
    ```
  - The "Show as table" control is a `<Button variant="ghost" size="sm" aria-pressed={showTable}>` labelled "Show as table" (when off) and "Show as chart" (when on). It is shown only in the ready state.
  - `chartColors.ts` exports:
    ```ts
    /** Series colours for multi-series charts, in order. Each is a CSS var reference, so light and dark follow the tokens. */
    export const seriesColors: readonly string[];      // ["var(--color-accent)", "var(--color-status-running)", "var(--color-status-awaiting)", "var(--color-status-success)", "var(--color-status-failed)", "var(--color-status-neutral)"]
    export function seriesColor(index: number): string; // wraps around seriesColors
    /** Status colour for a run status. Matches the StatusPill tones. */
    export function runStatusColor(status: RunStatus): string;
    ```
    `runStatusColor`: `SUCCESS` → `var(--color-status-success)`, `FAILED` → `var(--color-status-failed)`, `RUNNING` → `var(--color-status-running)`, `AWAITING_APPROVAL` → `var(--color-status-awaiting)`, `QUEUED` and `CANCELLED` → `var(--color-status-neutral)`.
  - Rendered DOM: the card root is a `<section aria-labelledby>` with the title as an `<h2>`. The chart area is wrapped in `<div role="img" aria-label="{title}">` when it is a chart. The table is `<table>` with `<caption>` = `table.caption`, `<th scope="col">` for each column, and `<th scope="row">` for the first column.

## Tasks

### Task 1: Dependency and colour helpers

- [ ] **Step 1: Write the failing test**

```ts
// frontend/src/ui/chartColors.test.ts
import { describe, expect, it } from "vitest";
import { runStatusColor, seriesColor, seriesColors } from "./chartColors";

describe("chartColors", () => {
  it("series colours are token references and wrap around", () => {
    expect(seriesColor(0)).toBe("var(--color-accent)");
    expect(seriesColor(seriesColors.length)).toBe(seriesColors[0]);
    expect(seriesColors.every((c) => c.startsWith("var(--color-"))).toBe(true);
  });
  it.each([
    ["SUCCESS", "var(--color-status-success)"],
    ["FAILED", "var(--color-status-failed)"],
    ["RUNNING", "var(--color-status-running)"],
    ["AWAITING_APPROVAL", "var(--color-status-awaiting)"],
    ["QUEUED", "var(--color-status-neutral)"],
    ["CANCELLED", "var(--color-status-neutral)"],
  ] as const)("%s maps to its status token", (status, token) => {
    expect(runStatusColor(status)).toBe(token);
  });
});
```

- [ ] **Step 2: Run it — expect FAIL**

  Run (from `frontend/`, Node 22): `pnpm vitest run src/ui/chartColors.test.ts`

- [ ] **Step 3: Implement**

  - `pnpm add recharts@3.10.1 --save-exact` in `frontend/`. Confirm `package.json` has `"recharts": "3.10.1"` with no caret.
  - `chartColors.ts` as in **Produces**. Import `RunStatus` as a type from `./StatusPill`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `pnpm vitest run src/ui/chartColors.test.ts`

- [ ] **Step 5: Commit**: `git commit -m "feat(ui): add recharts and chart colour tokens"`

### Task 2: ChartCard states and table view

- [ ] **Step 1: Write the failing test**

```tsx
// frontend/src/ui/ChartCard.test.tsx
import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";
import { ChartCard } from "./ChartCard";

const table = {
  caption: "Runs per day",
  columns: [
    { key: "day", label: "Day" },
    { key: "success", label: "Succeeded" },
  ],
  rows: [
    { day: "2026-11-27", success: 4 },
    { day: "2026-11-28", success: null },
  ],
};

describe("ChartCard", () => {
  it("shows a skeleton while loading and no chart or toggle", () => {
    render(<ChartCard title="Runs per day" state="loading" chart={<div>CHART</div>} table={table} />);
    expect(screen.queryByText("CHART")).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Show as table" })).not.toBeInTheDocument();
    expect(screen.getByTestId("chart-skeleton")).toBeInTheDocument();
  });
  it("shows the empty message when state is empty", () => {
    render(<ChartCard title="Runs per day" state="empty" chart={<div>CHART</div>} table={table} />);
    expect(screen.getByText("No data for this range.")).toBeInTheDocument();
  });
  it("uses the custom empty message", () => {
    render(<ChartCard title="Runs per day" state="empty" emptyMessage="No runs yet." chart={null} table={table} />);
    expect(screen.getByText("No runs yet.")).toBeInTheDocument();
  });
  it("shows the error and calls onRetry", async () => {
    const onRetry = vi.fn();
    render(
      <ChartCard title="Runs per day" state="error" error={{ message: "Analytics failed", code: "INTERNAL" }}
        onRetry={onRetry} chart={null} table={table} />,
    );
    expect(screen.getByRole("alert")).toHaveTextContent("Analytics failed");
    await userEvent.click(screen.getByRole("button", { name: "Retry" }));
    expect(onRetry).toHaveBeenCalledOnce();
  });
  it("renders the chart when ready", () => {
    render(<ChartCard title="Runs per day" state="ready" chart={<div>CHART</div>} table={table} />);
    expect(screen.getByText("CHART")).toBeInTheDocument();
  });
  it("Show as table swaps the chart for an accessible table and back", async () => {
    render(<ChartCard title="Runs per day" state="ready" chart={<div>CHART</div>} table={table} />);
    await userEvent.click(screen.getByRole("button", { name: "Show as table" }));
    expect(screen.queryByText("CHART")).not.toBeInTheDocument();
    const grid = screen.getByRole("table", { name: "Runs per day" });
    expect(screen.getByRole("columnheader", { name: "Succeeded" })).toBeInTheDocument();
    expect(screen.getByRole("rowheader", { name: "2026-11-27" })).toBeInTheDocument();
    expect(screen.getByRole("cell", { name: "–" })).toBeInTheDocument(); // null shows an en dash
    expect(screen.getByRole("button", { name: "Show as chart" })).toHaveAttribute("aria-pressed", "true");
    await userEvent.click(screen.getByRole("button", { name: "Show as chart" }));
    expect(screen.getByText("CHART")).toBeInTheDocument();
  });
});
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `pnpm vitest run src/ui/ChartCard.test.tsx`

- [ ] **Step 3: Implement** `frontend/src/ui/ChartCard.tsx`

  - Outer `<section className="flex flex-col gap-3 rounded-card border border-border bg-surface p-4 shadow-raised">` with a header row: `<h2 className="text-base font-medium text-fg">` title, `<p className="text-sm text-fg-muted">` description, and the toggle button on the right.
  - `state === "loading"`: `<Skeleton data-testid="chart-skeleton" className="h-64 w-full" />`. Check `Skeleton.tsx` for its props first and pass `data-testid` only if it forwards props.
  - `state === "empty"`: `<EmptyState icon={BarChart3} title={emptyMessage ?? "No data for this range."} />`. Use `title` for the message so the copy is one line, and omit `description`.
  - `state === "error"`: `<ErrorState error={error!} onRetry={onRetry ?? noop} />`. If `error` is missing, pass `{ message: "Could not load this chart." }`.
  - `state === "ready"`: if `showTable` is false, `<div role="img" aria-label={title} className="h-64 w-full min-w-0">{chart}</div>`. If true, a `<table className="w-full text-sm">` whose `<caption>` is visible (`text-left text-xs text-fg-muted`), so it reads as the table heading. Render header and rows as described in **Produces**. Format with `column.format` or `String(value)`, with `null` shown as `"–"`.
  - Keep the component under 200 lines. Put the table in a private `ChartDataTable` function in the same file.
  - Use `useState(false)` for `showTable`. Keep the choice across refetches. Hide the toggle when the state is not "ready".

- [ ] **Step 4: Run it — expect PASS**

  Run: `pnpm vitest run src/ui/ChartCard.test.tsx`

- [ ] **Step 5: Commit**: `git commit -m "feat(ui): ChartCard with four data states and table view"`

### Task 3: Story, export and axe check

- [ ] **Step 1: Write the failing test**

```tsx
// Added to frontend/src/ui/ChartCard.test.tsx
it("exports ChartCard from the ui barrel", async () => {
  const barrel = await import("./index");
  expect(barrel.ChartCard).toBe(ChartCard);
  expect(barrel.runStatusColor("SUCCESS")).toBe("var(--color-status-success)");
});
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `pnpm vitest run src/ui/ChartCard.test.tsx`

- [ ] **Step 3: Implement**

  - Export from `frontend/src/ui/index.ts`: `ChartCard`, `type ChartCardProps`, `type ChartCardState`, `type ChartTableColumn`, `seriesColors`, `seriesColor`, `runStatusColor`.
  - `ChartCard.stories.tsx` with stories `Loading`, `Empty`, `Error`, `Ready` (a Recharts `BarChart` stacked by `runStatusColor`, 7 days of sample data), and `ReadyDark` with `parameters.themes` as the other stories do. Use the same story conventions as `Badge.stories.tsx`.
  - Confirm the Storybook axe run passes in both themes (`pnpm build-storybook` and the existing a11y test runner, as other stories do).

- [ ] **Step 4: Run it — expect PASS**

  Run: `pnpm vitest run src/ui/ChartCard.test.tsx && pnpm lint && pnpm build`

- [ ] **Step 5: Commit**: `git commit -m "feat(ui): ChartCard stories and barrel exports"`

---

## Done when

- [ ] All tasks above are committed on `ticket/anl-03`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] `recharts` is pinned at `3.10.1` in `package.json`.
- [ ] The stories pass the axe check in light and dark.
- [ ] PR description lists what this ticket **Produces** so ANL-04 can start (the `ChartCard` props, `seriesColors`, `runStatusColor`).
