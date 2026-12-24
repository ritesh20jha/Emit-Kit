import { Bar, BarChart, CartesianGrid, Legend, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";
import type { components } from "@/lib/api/generated/schema";
import { ChartCard, seriesColor } from "@/ui";
import {
  axisStyle,
  cardProps,
  type ChartProps,
  DAY_COLUMN,
  dayAxisProps,
  dayTooltipProps,
  formatSeconds,
  gridProps,
} from "./shared";

type StepName = components["schemas"]["StepName"];

/** Pipeline order. A step keeps its colour from this position, even when earlier steps are missing from the range. */
const STEP_ORDER: StepName[] = [
  "FETCH_SPEC",
  "PARSE_SPEC",
  "LINT_SPEC",
  "DIFF_SPEC",
  "CALC_VERSION",
  "BREAKING_GATE",
  "RUN_GENERATORS",
  "SYNTAX_CHECK",
  "PACKAGE_ARTIFACT",
  "COMMIT_OUTPUT",
  "FINALIZE",
];

const STEP_LABELS: Record<StepName, string> = {
  FETCH_SPEC: "Fetch spec",
  PARSE_SPEC: "Parse spec",
  LINT_SPEC: "Lint spec",
  DIFF_SPEC: "Diff spec",
  CALC_VERSION: "Calculate version",
  BREAKING_GATE: "Breaking gate",
  RUN_GENERATORS: "Run generators",
  SYNTAX_CHECK: "Syntax check",
  PACKAGE_ARTIFACT: "Package artifact",
  COMMIT_OUTPUT: "Commit output",
  FINALIZE: "Finalize",
};

interface StepSeries {
  /** Safe chart key. Step names can contain dots from a newer backend, which Recharts would read as a path. */
  key: string;
  /** The key in stepP95Ms. */
  step: string;
  label: string;
  color: string;
}

/** A colour per position: the first six are the series palette, the rest are a lighter mix of it. */
function stepColor(position: number): string {
  return position < 6 ? seriesColor(position) : `color-mix(in srgb, ${seriesColor(position)} 45%, var(--color-surface))`;
}

function isStepName(step: string): step is StepName {
  return (STEP_ORDER as string[]).includes(step);
}

/** The steps in any day of the range: known steps in pipeline order, then unknown keys in first-seen order. */
function stepSeries(days: ChartProps["days"]): StepSeries[] {
  const seen = new Set(days.flatMap((day) => Object.keys(day.stepP95Ms)));
  const known = STEP_ORDER.filter((step) => seen.has(step));
  const unknown = [...seen].filter((step) => !isStepName(step));
  return [
    ...known.map((step) => ({ step, label: STEP_LABELS[step], color: stepColor(STEP_ORDER.indexOf(step)) })),
    ...unknown.map((step, index) => ({ step, label: step, color: stepColor(STEP_ORDER.length + index) })),
  ].map((series, index) => ({ ...series, key: `s${index}` }));
}

/** The p95 duration of each pipeline step, stacked per day. */
export function StepDurationChart(props: ChartProps) {
  const series = stepSeries(props.days);
  const rows = props.days.map((day) => ({
    day: day.day,
    ...Object.fromEntries(series.map(({ key, step }) => [key, day.stepP95Ms[step] ?? null])),
  }));
  return (
    <ChartCard
      title="Duration per step"
      description="p95 per step, stacked."
      {...cardProps(props)}
      chart={
        <ResponsiveContainer width="100%" height="100%">
          <BarChart data={rows} accessibilityLayer={false}>
            <CartesianGrid {...gridProps} />
            <XAxis {...dayAxisProps} />
            <YAxis {...axisStyle} tickFormatter={formatSeconds} />
            <Tooltip {...dayTooltipProps} formatter={(value) => formatSeconds(Number(value))} />
            <Legend itemSorter={null} />
            {series.map(({ key, label, color }) => (
              <Bar key={key} dataKey={key} name={label} stackId="steps" fill={color} isAnimationActive={false} />
            ))}
          </BarChart>
        </ResponsiveContainer>
      }
      table={{
        caption: "Duration per step by day",
        columns: [DAY_COLUMN, ...series.map(({ key, label }) => ({ key, label, format: formatSeconds }))],
        rows,
      }}
    />
  );
}
