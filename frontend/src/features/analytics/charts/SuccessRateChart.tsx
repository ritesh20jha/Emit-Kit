import { CartesianGrid, Line, LineChart, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";
import { ChartCard, seriesColor } from "@/ui";
import {
  axisStyle,
  cardProps,
  type ChartProps,
  DAY_COLUMN,
  dayAxisProps,
  dayLabel,
  formatPercent,
  gridProps,
  lineCursor,
  lineActiveDot,
  lineDot,
  NO_FINISHED_RUNS_MESSAGE,
  stateWithValues,
  tooltipBase,
} from "./shared";

export function SuccessRateChart(props: ChartProps) {
  // A day with no runs has no rate: null leaves a gap in the line and a dash in the table.
  const rows = props.days.map((day) => ({ day: day.day, rate: day.successRate === null ? null : day.successRate * 100 }));
  return (
    <ChartCard
      title="Success rate"
      {...cardProps({ ...props, state: stateWithValues(props.state, rows.map((row) => row.rate)) }, NO_FINISHED_RUNS_MESSAGE)}
      chart={
        <ResponsiveContainer width="100%" height="100%">
          <LineChart data={rows} accessibilityLayer={false}>
            <CartesianGrid {...gridProps} />
            <XAxis {...dayAxisProps} />
            <YAxis {...axisStyle} domain={[0, 100]} tickFormatter={(value: number) => `${value}%`} />
            <Tooltip {...tooltipBase} cursor={lineCursor} labelFormatter={dayLabel} formatter={(value) => formatPercent(Number(value))} />
            <Line
              dataKey="rate"
              name="Success rate"
              stroke={seriesColor(0)}
              dot={lineDot(seriesColor(0))}
              activeDot={lineActiveDot(seriesColor(0))}
              connectNulls={false}
              isAnimationActive={false}
            />
          </LineChart>
        </ResponsiveContainer>
      }
      table={{
        caption: "Success rate by day",
        columns: [DAY_COLUMN, { key: "rate", label: "Success rate", format: formatPercent }],
        rows,
      }}
    />
  );
}
