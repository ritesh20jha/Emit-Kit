import { useQuery } from "@tanstack/react-query";
import { failureFeedback } from "@/lib/api/appError";
import { usePermission } from "@/lib/auth/permissions";
import { type ChartCardState, NoAccessState, PageHeader } from "@/ui";
import { analyticsQuery } from "./api";
import { AnalyticsFilters } from "./AnalyticsFilters";
import { BreakingChangesChart } from "./charts/BreakingChangesChart";
import { DurationChart } from "./charts/DurationChart";
import { FailureCodesChart } from "./charts/FailureCodesChart";
import { RunsByStatusChart } from "./charts/RunsByStatusChart";
import { type ChartProps } from "./charts/shared";
import { StepDurationChart } from "./charts/StepDurationChart";
import { SuccessRateChart } from "./charts/SuccessRateChart";
import { VersionsReleasedChart } from "./charts/VersionsReleasedChart";
import { type AnalyticsSearch, type RangeDays, rangeDates } from "./range";

export interface AnalyticsPageProps {
  orgId: string;
  range: RangeDays;
  projectId?: string;
  /** Writes the next search. The route turns it into the URL. */
  onSearchChange: (next: AnalyticsSearch) => void;
}

/** The org's run analytics. The filters live in the URL, so a view can be bookmarked and survives a reload. */
export function AnalyticsPage({ orgId, range, projectId, onSearchChange }: AnalyticsPageProps) {
  const canView = usePermission("ANALYTICS_VIEW", orgId);

  return (
    <div className="flex flex-col gap-6">
      <PageHeader title="Analytics" description="Runs, success and timing across this organization." />
      {canView ? (
        <AnalyticsContent orgId={orgId} range={range} projectId={projectId} onSearchChange={onSearchChange} />
      ) : (
        <NoAccessState action="view analytics" />
      )}
    </div>
  );
}

/** Mounted only for a user who may view analytics, so the report is never requested for anyone else. */
function AnalyticsContent({ orgId, range, projectId, onSearchChange }: AnalyticsPageProps) {
  const report = useQuery(analyticsQuery(orgId, { projectId, ...rangeDates(range, new Date()) }));
  const days = report.data?.days ?? [];
  // A failed refetch keeps the data already on screen. Only a failure with nothing to show is an error.
  const state: ChartCardState = report.data
    ? days.every((day) => day.runs === 0) ? "empty" : "ready"
    : report.isError ? "error" : "loading";
  const chartProps: ChartProps = {
    days,
    state,
    error: report.isError ? failureFeedback(report.error) : undefined,
    onRetry: () => void report.refetch(),
  };

  return (
    <>
      <AnalyticsFilters orgId={orgId} search={{ range, projectId }} onChange={onSearchChange} />
      <div className="grid grid-cols-1 gap-4 lg:grid-cols-2 [&>*]:min-w-0">
        <RunsByStatusChart {...chartProps} />
        <SuccessRateChart {...chartProps} />
        <DurationChart {...chartProps} />
        <StepDurationChart {...chartProps} />
        <FailureCodesChart {...chartProps} topFailureCodes={report.data?.topFailureCodes ?? []} />
        <BreakingChangesChart {...chartProps} />
        <VersionsReleasedChart {...chartProps} />
      </div>
    </>
  );
}
