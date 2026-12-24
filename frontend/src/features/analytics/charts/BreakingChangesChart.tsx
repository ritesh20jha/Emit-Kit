import { DailyCountChart, type ChartProps } from "./shared";

export function BreakingChangesChart(props: ChartProps) {
  return (
    <DailyCountChart
      title="Breaking changes"
      caption="Breaking changes by day"
      label="Breaking changes"
      field="breakingCount"
      {...props}
    />
  );
}
