import { usePermission } from "@/lib/auth/permissions";
import { NoAccessState, PageHeader } from "@/ui";
import { AnalyticsFilters } from "./AnalyticsFilters";
import type { AnalyticsSearch, RangeDays } from "./range";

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
        <AnalyticsFilters range={range} onRangeChange={(next) => onSearchChange({ range: next, projectId })} />
      ) : (
        <NoAccessState action="view analytics" />
      )}
    </div>
  );
}
