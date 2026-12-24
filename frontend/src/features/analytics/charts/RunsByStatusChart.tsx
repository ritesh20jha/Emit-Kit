import { Bar, BarChart, CartesianGrid, Legend, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";
import { ChartCard, type RunStatus, runStatusColor } from "@/ui";
import { cardProps, type ChartProps, countAxisProps, dayAxisProps, dayTooltipProps, DAY_COLUMN, gridProps } from "./shared";

/** Stacking and table order. Only statuses with a count in the range get a bar. */
const SERIES: Array<{ status: RunStatus; label: string }> = [
  { status: "QUEUED", label: "Queued" },
  { status: "RUNNING", label: "Running" },
  { status: "AWAITING_APPROVAL", label: "Awaiting approval" },
  { status: "SUCCESS", label: "Succeeded" },
  { status: "FAILED", label: "Failed" },
  { status: "CANCELLED", label: "Cancelled" },
];

export function RunsByStatusChart(props: ChartProps) {
  const series = SERIES.filter(({ status }) => props.days.some((day) => (day.statusCounts[status] ?? 0) > 0));
  const rows = props.days.map((day) => ({
    day: day.day,
    ...Object.fromEntries(series.map(({ status }) => [status, day.statusCounts[status] ?? 0])),
  }));
  return (
    <ChartCard
      title="Runs per day"
      description="Stacked by status."
      {...cardProps(props)}
      chart={
        <ResponsiveContainer width="100%" height="100%">
          <BarChart data={rows} accessibilityLayer={false}>
            <CartesianGrid {...gridProps} />
            <XAxis {...dayAxisProps} />
            <YAxis {...countAxisProps} />
            <Tooltip {...dayTooltipProps} />
            <Legend itemSorter={null} />
            {series.map(({ status, label }) => (
              <Bar
                key={status}
                dataKey={status}
                name={label}
                stackId="runs"
                fill={runStatusColor(status)}
                isAnimationActive={false}
              />
            ))}
          </BarChart>
        </ResponsiveContainer>
      }
      table={{
        caption: "Runs per day, by status",
        columns: [DAY_COLUMN, ...series.map(({ status, label }) => ({ key: status, label }))],
        rows,
      }}
    />
  );
}
