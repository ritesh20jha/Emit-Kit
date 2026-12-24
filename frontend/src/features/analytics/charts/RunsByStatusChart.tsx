import { Bar, BarChart, CartesianGrid, Legend, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";
import { ChartCard, type RunStatus, runStatusColor, runStatusLabel } from "@/ui";
import {
  barCursor,
  cardProps,
  type ChartProps,
  countAxisProps,
  dayAxisProps,
  dayLabel,
  DAY_COLUMN,
  gridProps,
  legendProps,
  tint,
  tooltipBase,
} from "./shared";

/** Stacking and table order. Only statuses with a count in the range get a bar. */
const STATUSES: RunStatus[] = ["QUEUED", "RUNNING", "AWAITING_APPROVAL", "SUCCESS", "FAILED", "CANCELLED"];

/** Queued and Cancelled share the neutral, so Queued is lightened to stay distinct in the stack. */
function statusColor(status: RunStatus): string {
  return status === "QUEUED" ? tint(runStatusColor("QUEUED")) : runStatusColor(status);
}

export function RunsByStatusChart(props: ChartProps) {
  const statuses = STATUSES.filter((status) => props.days.some((day) => (day.statusCounts[status] ?? 0) > 0));
  const rows = props.days.map((day) => ({
    day: day.day,
    ...Object.fromEntries(statuses.map((status) => [status, day.statusCounts[status] ?? 0])),
  }));
  return (
    <ChartCard
      title="Runs per day"
      description="Stacked by status."
      {...cardProps(props)}
      chart={
        <ResponsiveContainer width="100%" height="100%">
          {/* Recharts keeps series in registration order, so the chart remounts when a status joins. */}
          <BarChart key={statuses.join()} data={rows} accessibilityLayer={false}>
            <CartesianGrid {...gridProps} />
            <XAxis {...dayAxisProps} />
            <YAxis {...countAxisProps} />
            <Tooltip {...tooltipBase} cursor={barCursor} labelFormatter={dayLabel} />
            <Legend {...legendProps} />
            {statuses.map((status) => (
              <Bar
                key={status}
                dataKey={status}
                name={runStatusLabel(status)}
                stackId="runs"
                fill={statusColor(status)}
                isAnimationActive={false}
              />
            ))}
          </BarChart>
        </ResponsiveContainer>
      }
      table={{
        caption: "Runs per day, by status",
        columns: [DAY_COLUMN, ...statuses.map((status) => ({ key: status, label: runStatusLabel(status) }))],
        rows,
      }}
    />
  );
}
