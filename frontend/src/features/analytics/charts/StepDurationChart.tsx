import { Bar, BarChart, CartesianGrid, Legend, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";
import { ChartCard } from "@/ui";
import { stepSeries } from "./steps";
import {
  axisStyle,
  barCursor,
  cardProps,
  type ChartProps,
  DAY_COLUMN,
  dayAxisProps,
  dayLabel,
  formatSeconds,
  formatSecondsTick,
  gridProps,
  legendProps,
  NO_STEP_TIMINGS_MESSAGE,
  stateWithValues,
  tooltipBase,
} from "./shared";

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
      {...cardProps({ ...props, state: stateWithValues(props.state, props.days.flatMap((day) => series.map(({ step }) => day.stepP95Ms[step] ?? null))) }, NO_STEP_TIMINGS_MESSAGE)}
      chart={
        <ResponsiveContainer width="100%" height="100%">
          <BarChart data={rows} accessibilityLayer={false}>
            <CartesianGrid {...gridProps} />
            <XAxis {...dayAxisProps} />
            <YAxis {...axisStyle} tickFormatter={formatSecondsTick} />
            <Tooltip {...tooltipBase} cursor={barCursor} labelFormatter={dayLabel} formatter={(value) => formatSeconds(Number(value))} />
            <Legend {...legendProps} />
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
