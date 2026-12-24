import { Bar, BarChart, CartesianGrid, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";
import type { components } from "@/lib/api/generated/schema";
import { ChartCard, type ChartCardState, type ChartTableColumn, type FeedbackError, seriesColor } from "@/ui";

export type AnalyticsDay = components["schemas"]["AnalyticsDay"];

/** The props every chart card gets from the page. */
export interface ChartProps {
  days: AnalyticsDay[];
  state: ChartCardState;
  error?: FeedbackError;
  onRetry: () => void;
}

export const NO_RUNS_MESSAGE = "No runs in this range.";
export const NO_FINISHED_RUNS_MESSAGE = "No finished runs in this range.";
export const NO_STEP_TIMINGS_MESSAGE = "No step timings in this range.";

/** Ready data in which no value is set shows the empty state, so a card never draws nothing. */
export function stateWithValues(state: ChartCardState, values: Array<number | string | null>): ChartCardState {
  return state === "ready" && values.every((value) => value === null) ? "empty" : state;
}

/** True when no day in the range has a run. */
export function noRunsIn(days: AnalyticsDay[]): boolean {
  return days.every((day) => day.runs === 0);
}

const MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];

/** "2026-11-27" -> "Nov 27". Reads the string only, so no time zone can shift the day. */
export function formatDay(day: string): string {
  const [, month = "", date = ""] = day.split("-");
  return `${MONTHS[Number(month) - 1]} ${Number(date)}`;
}

/** Milliseconds as seconds with one decimal, e.g. "40.0 s". Null is a dash. */
export function formatSeconds(ms: number | string | null): string {
  if (ms === null) return "–";
  return `${(Number(ms) / 1000).toFixed(1)} s`;
}

/** An axis tick in seconds. Whole values drop the decimal: 35000 -> "35 s". */
export function formatSecondsTick(ms: number): string {
  return `${Number((ms / 1000).toFixed(1))} s`;
}

/** A percentage (0-100) with one decimal, e.g. "66.7%". Null is a dash. */
export function formatPercent(value: number | string | null): string {
  if (value === null) return "–";
  return `${Number(value).toFixed(1)}%`;
}

/** A colour mixed into the surface: a lighter tint that reads as its own series. */
export function tint(color: string, percent = 45): string {
  return `color-mix(in srgb, ${color} ${percent}%, var(--color-surface))`;
}

/** Tick and line styling for both axes. */
export const axisStyle = {
  tick: { fill: "var(--color-fg-muted)", fontSize: 12 },
  stroke: "var(--color-border)",
  tickLine: false,
};

/** Day axis: ticks are thinned so 90 days stay readable. */
export const dayAxisProps = { ...axisStyle, dataKey: "day", tickFormatter: formatDay, minTickGap: 16 };
/** Count axis: whole numbers only. */
export const countAxisProps = { ...axisStyle, allowDecimals: false };
export const gridProps = { vertical: false, stroke: "var(--color-border)" };

/**
 * Tooltip rows sort by this constant key. A stable sort keeps them in registration order, which is the order
 * the series mounted in. A series added later lands last, so RunsByStatusChart remounts when its statuses change.
 */
const keepSeriesOrder = () => 0;

/** Tooltip box and text in tokens, compact rows, above the legend, rows in series order. */
export const tooltipBase = {
  contentStyle: {
    backgroundColor: "var(--color-surface)",
    border: "1px solid var(--color-border)",
    borderRadius: "var(--radius-control)",
    color: "var(--color-fg)",
    fontSize: 12,
    padding: "6px 8px",
  },
  wrapperStyle: { zIndex: 10 },
  labelStyle: { color: "var(--color-fg-muted)" },
  itemStyle: { color: "var(--color-fg)", padding: 0, lineHeight: "1.4" },
  itemSorter: keepSeriesOrder,
};
/** Bars are hovered with a band behind them, not Recharts' hard-coded grey. */
export const barCursor = { fill: "var(--color-bg-muted)" };
/** Lines are hovered with a rule, not Recharts' hard-coded grey. */
export const lineCursor = { stroke: "var(--color-border-strong)" };
/** The tooltip label for a day chart. */
export const dayLabel = (label: unknown) => formatDay(String(label));

/** Legend entries keep the series swatch, and the text uses the foreground token. */
export const legendProps = {
  itemSorter: null,
  formatter: (value: string) => <span className="text-fg-muted">{value}</span>,
};

/** A line's dot filled with its series colour, so a lone day between two gaps still shows. */
export function lineDot(color: string) {
  return { r: 2, fill: color, strokeWidth: 0 };
}

/** The dot under the pointer: series colour, with a surface ring instead of Recharts' white one. */
export function lineActiveDot(color: string) {
  return { r: 4, fill: color, stroke: "var(--color-surface)", strokeWidth: 2 };
}

/**
 * The ChartCard props every chart shares. A range with no runs at all says so on every card. Otherwise the card
 * names what is missing (`ownMessage`).
 */
export function cardProps({ state, error, onRetry, days }: ChartProps, ownMessage = NO_RUNS_MESSAGE) {
  return { state, error, onRetry, emptyMessage: noRunsIn(days) ? NO_RUNS_MESSAGE : ownMessage };
}

/** The day column of a table: the formatted day as the row header. */
export const DAY_COLUMN: ChartTableColumn = {
  key: "day",
  label: "Day",
  format: (value) => (typeof value === "string" ? formatDay(value) : "–"),
};

/** One bar per day for a single count. Shared by the breaking-change and versions-released cards. */
export function DailyCountChart({
  title,
  caption,
  label,
  field,
  ...props
}: ChartProps & { title: string; caption: string; label: string; field: "breakingCount" | "versionsReleased" }) {
  const rows = props.days.map((day) => ({ day: day.day, count: day[field] }));
  return (
    <ChartCard
      title={title}
      {...cardProps(props)}
      chart={
        <ResponsiveContainer width="100%" height="100%">
          <BarChart data={rows} accessibilityLayer={false}>
            <CartesianGrid {...gridProps} />
            <XAxis {...dayAxisProps} />
            <YAxis {...countAxisProps} />
            <Tooltip {...tooltipBase} cursor={barCursor} labelFormatter={dayLabel} />
            <Bar dataKey="count" name={label} fill={seriesColor(0)} isAnimationActive={false} />
          </BarChart>
        </ResponsiveContainer>
      }
      table={{
        caption,
        columns: [DAY_COLUMN, { key: "count", label }],
        rows,
      }}
    />
  );
}
