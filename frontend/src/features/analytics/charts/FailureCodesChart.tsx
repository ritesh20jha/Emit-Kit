import { Bar, BarChart, CartesianGrid, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";
import type { components } from "@/lib/api/generated/schema";
import { ChartCard, runStatusColor } from "@/ui";
import { axisStyle, cardProps, type ChartProps, countAxisProps, NO_RUNS_MESSAGE, tooltipProps } from "./shared";

type TopFailureCode = components["schemas"]["TopFailureCode"];

export interface FailureCodesChartProps extends ChartProps {
  topFailureCodes: TopFailureCode[];
}

/** The most common failure codes in the range, not per day. Empty when no run in the range failed. */
export function FailureCodesChart({ topFailureCodes, ...props }: FailureCodesChartProps) {
  const noRuns = props.days.every((day) => day.runs === 0);
  const empty = props.state === "ready" && topFailureCodes.length === 0;
  // Wide enough for the longest code, with a cap so one long code cannot squeeze the bars.
  const labelWidth = Math.min(240, Math.max(96, ...topFailureCodes.map((item) => item.code.length * 7 + 16)));
  return (
    <ChartCard
      title="Top failure codes"
      {...cardProps({ ...props, state: empty ? "empty" : props.state }, noRuns ? NO_RUNS_MESSAGE : "No failures in this range.")}
      chart={
        <ResponsiveContainer width="100%" height="100%">
          <BarChart data={topFailureCodes} layout="vertical" accessibilityLayer={false}>
            <CartesianGrid horizontal={false} stroke="var(--color-border)" />
            <XAxis type="number" {...countAxisProps} />
            <YAxis type="category" dataKey="code" width={labelWidth} interval={0} {...axisStyle} />
            <Tooltip {...tooltipProps} />
            <Bar dataKey="count" name="Count" fill={runStatusColor("FAILED")} isAnimationActive={false} />
          </BarChart>
        </ResponsiveContainer>
      }
      table={{
        caption: "Top failure codes",
        columns: [
          { key: "code", label: "Code" },
          { key: "count", label: "Count" },
        ],
        rows: topFailureCodes,
      }}
    />
  );
}
