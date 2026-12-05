import type { Meta, StoryObj } from "@storybook/react-vite";
import { Bar, BarChart, CartesianGrid, Legend, ResponsiveContainer, XAxis, YAxis } from "recharts";
import { ChartCard } from "./ChartCard";
import { runStatusColor } from "./chartColors";
import type { RunStatus } from "./StatusPill";

const SERIES: Array<{ status: RunStatus; label: string }> = [
  { status: "SUCCESS", label: "Succeeded" },
  { status: "FAILED", label: "Failed" },
  { status: "RUNNING", label: "Running" },
  { status: "AWAITING_APPROVAL", label: "Awaiting approval" },
];

// Fixed dates and counts, so the screenshots are deterministic.
const RUNS_BY_DAY = [
  { day: "2026-11-29", SUCCESS: 12, FAILED: 2, RUNNING: 1, AWAITING_APPROVAL: 0 },
  { day: "2026-11-30", SUCCESS: 9, FAILED: 1, RUNNING: 2, AWAITING_APPROVAL: 1 },
  { day: "2026-12-01", SUCCESS: 15, FAILED: 0, RUNNING: 0, AWAITING_APPROVAL: 2 },
  { day: "2026-12-02", SUCCESS: 7, FAILED: 3, RUNNING: 1, AWAITING_APPROVAL: 0 },
  { day: "2026-12-03", SUCCESS: 11, FAILED: 1, RUNNING: 3, AWAITING_APPROVAL: 1 },
  { day: "2026-12-04", SUCCESS: 14, FAILED: 2, RUNNING: 0, AWAITING_APPROVAL: 0 },
  { day: "2026-12-05", SUCCESS: 8, FAILED: 0, RUNNING: 2, AWAITING_APPROVAL: 3 },
];

const axisStyle = {
  tick: { fill: "var(--color-fg-muted)", fontSize: 12 },
  stroke: "var(--color-border)",
};

function RunsChart() {
  return (
    <ResponsiveContainer width="100%" height="100%">
      <BarChart data={RUNS_BY_DAY} accessibilityLayer={false}>
        <CartesianGrid vertical={false} stroke="var(--color-border)" />
        <XAxis dataKey="day" tickLine={false} {...axisStyle} />
        <YAxis allowDecimals={false} tickLine={false} axisLine={false} {...axisStyle} />
        {/* itemSorter={null}: keep the series order (stack and table order), not Recharts' alphabetical default. */}
        <Legend itemSorter={null} />
        {SERIES.map(({ status, label }) => (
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
  );
}

const meta = {
  title: "UI/ChartCard",
  component: ChartCard,
  decorators: [
    (Story) => (
      <div className="max-w-2xl">
        <Story />
      </div>
    ),
  ],
  args: {
    title: "Runs per day",
    description: "Last 7 days, stacked by status.",
    state: "ready",
    chart: <RunsChart />,
    table: {
      caption: "Runs per day, by status",
      columns: [
        { key: "day", label: "Day" },
        ...SERIES.map(({ status, label }) => ({ key: status, label })),
      ],
      rows: RUNS_BY_DAY,
    },
  },
} satisfies Meta<typeof ChartCard>;

export default meta;
type Story = StoryObj<typeof meta>;

export const Loading: Story = {
  args: { state: "loading" },
};

export const Empty: Story = {
  args: { state: "empty" },
};

export const Error: Story = {
  args: {
    state: "error",
    error: { message: "Analytics failed", code: "INTERNAL" },
    onRetry: () => {},
  },
};

export const Ready: Story = {
  args: { state: "ready" },
};
