import { DailyCountChart, type ChartProps } from "./shared";

export function VersionsReleasedChart(props: ChartProps) {
  return (
    <DailyCountChart
      title="Versions released"
      caption="Versions released by day"
      label="Versions released"
      field="versionsReleased"
      {...props}
    />
  );
}
