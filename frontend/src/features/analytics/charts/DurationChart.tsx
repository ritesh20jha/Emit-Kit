import { CartesianGrid, Legend, Line, LineChart, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";
import { ChartCard, seriesColor } from "@/ui";
import {
  axisStyle,
  cardProps,
  type ChartProps,
  DAY_COLUMN,
  dayAxisProps,
  dayLabel,
  formatSeconds,
  formatSecondsTick,
  gridProps,
  legendProps,
  lineCursor,
  lineActiveDot,
  lineDot,
  NO_FINISHED_RUNS_MESSAGE,
  stateWithValues,
  tooltipBase,
} from "./shared";

export function DurationChart(props: ChartProps) {
  const rows = props.days.map((day) => ({ day: day.day, p50: day.p50Ms, p95: day.p95Ms }));
  return (
    <ChartCard
      title="Run duration"
      description="Median and 95th percentile per day."
      {...cardProps({ ...props, state: stateWithValues(props.state, rows.flatMap((row) => [row.p50, row.p95])) }, NO_FINISHED_RUNS_MESSAGE)}
      chart={
        <ResponsiveContainer width="100%" height="100%">
          <LineChart data={rows} accessibilityLayer={false}>
            <CartesianGrid {...gridProps} />
            <XAxis {...dayAxisProps} />
            <YAxis {...axisStyle} tickFormatter={formatSecondsTick} />
            <Tooltip {...tooltipBase} cursor={lineCursor} labelFormatter={dayLabel} formatter={(value) => formatSeconds(Number(value))} />
            <Legend {...legendProps} />
            <Line dataKey="p50" name="Median (p50)" stroke={seriesColor(0)} dot={lineDot(seriesColor(0))} activeDot={lineActiveDot(seriesColor(0))} connectNulls={false} isAnimationActive={false} />
            <Line dataKey="p95" name="p95" stroke={seriesColor(1)} dot={lineDot(seriesColor(1))} activeDot={lineActiveDot(seriesColor(1))} connectNulls={false} isAnimationActive={false} />
          </LineChart>
        </ResponsiveContainer>
      }
      table={{
        caption: "Run duration by day",
        columns: [
          DAY_COLUMN,
          { key: "p50", label: "Median (p50)", format: formatSeconds },
          { key: "p95", label: "p95", format: formatSeconds },
        ],
        rows,
      }}
    />
  );
}
