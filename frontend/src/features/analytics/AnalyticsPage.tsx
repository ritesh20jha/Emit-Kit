import { useQuery } from "@tanstack/react-query";
import { failureFeedback } from "@/lib/api/appError";
import { usePermission } from "@/lib/auth/permissions";
import { ErrorState, NoAccessState, PageHeader, Skeleton } from "@/ui";
import { analyticsQuery } from "./api";
import { AnalyticsFilters } from "./AnalyticsFilters";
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

  return (
    <>
      <AnalyticsFilters orgId={orgId} search={{ range, projectId }} onChange={onSearchChange} />
      {report.isPending && (
        <div role="status" aria-label="Loading analytics" aria-busy="true">
          <Skeleton className="h-64" />
        </div>
      )}
      {report.isError && <ErrorState error={failureFeedback(report.error)} onRetry={() => void report.refetch()} />}
    </>
  );
}
