import { Bar, BarChart, CartesianGrid, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";
import type { components } from "@/lib/api/generated/schema";
import { ChartCard, runStatusColor } from "@/ui";
import {
  axisStyle,
  barCursor,
  cardProps,
  type ChartProps,
  countAxisProps,
  NO_RUNS_MESSAGE,
  noRunsIn,
  tooltipBase,
} from "./shared";

type TopFailureCode = components["schemas"]["TopFailureCode"];

/** Wide enough for the longest code the backend sends (SECRETS_UNAVAILABLE, 19 characters). */
const LABEL_WIDTH = 160;

export interface FailureCodesChartProps extends ChartProps {
  topFailureCodes: TopFailureCode[];
}

/** The most common failure codes in the range, not per day. Empty when no run in the range failed. */
export function FailureCodesChart({ topFailureCodes, ...props }: FailureCodesChartProps) {
  const empty = props.state === "ready" && topFailureCodes.length === 0;
  return (
    <ChartCard
      title="Top failure codes"
      {...cardProps({ ...props, state: empty ? "empty" : props.state }, noRunsIn(props.days) ? NO_RUNS_MESSAGE : "No failures in this range.")}
      chart={
        <ResponsiveContainer width="100%" height="100%">
          <BarChart data={topFailureCodes} layout="vertical" accessibilityLayer={false}>
            <CartesianGrid horizontal={false} stroke="var(--color-border)" />
            <XAxis type="number" {...countAxisProps} />
            <YAxis type="category" dataKey="code" width={LABEL_WIDTH} interval={0} {...axisStyle} />
            <Tooltip {...tooltipBase} cursor={barCursor} />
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
