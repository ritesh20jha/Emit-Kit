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

/** A percentage (0-100) with one decimal, e.g. "66.7%". Null is a dash. */
export function formatPercent(value: number | string | null): string {
  if (value === null) return "–";
  return `${Number(value).toFixed(1)}%`;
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
export const tooltipProps = {
  contentStyle: {
    backgroundColor: "var(--color-surface)",
    border: "1px solid var(--color-border)",
    borderRadius: "var(--radius-control)",
    color: "var(--color-fg)",
    fontSize: 12,
  },
};
/** The tooltip for a day chart: the label is the formatted day. */
export const dayTooltipProps = { ...tooltipProps, labelFormatter: (label: unknown) => formatDay(String(label)) };

/** The ChartCard props every chart shares. */
export function cardProps({ state, error, onRetry }: ChartProps, emptyMessage = NO_RUNS_MESSAGE) {
  return { state, error, onRetry, emptyMessage };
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
            <Tooltip {...dayTooltipProps} />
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
