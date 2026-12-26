import { type UseQueryResult, useInfiniteQuery, useQuery } from "@tanstack/react-query";
import { ScrollText } from "lucide-react";
import { AppError, failureFeedback } from "@/lib/api/appError";
import { usePermission } from "@/lib/auth/permissions";
import { type FeatureFlag, featuresQueryOptions, type FeatureStatus, useFeatureStatus } from "@/lib/features";
import { EmptyState, ErrorState, NoAccessState, PageHeader, Skeleton } from "@/ui";
import { auditQuery } from "./api";
import { AuditTable } from "./AuditTable";
import type { AuditSearch } from "./schemas";

export interface AuditPageProps {
  orgId: string;
  search: AuditSearch;
  /** Writes the next search. The route turns it into the URL. */
  onSearchChange: (next: AuditSearch, options: { replace: boolean }) => void;
}

/** The org's audit log, for admins. Gates run in order: the flag, then the permission, then the data. */
export function AuditPage({ orgId, search }: AuditPageProps) {
  const flag = useFeatureStatus("AUDIT_LOG", orgId);
  // Read here rather than in a child: a child that mounts after a failure would refetch the failed flag request again.
  const flags = useQuery(featuresQueryOptions(orgId));
  return (
    <div className="flex flex-col gap-6">
      <PageHeader title="Audit log" description="Admin actions and changes in this organization, newest first." />
      <AuditBody orgId={orgId} search={search} flag={flag} flags={flags} />
    </div>
  );
}

interface AuditBodyProps {
  orgId: string;
  search: AuditSearch;
  flag: FeatureStatus;
  flags: UseQueryResult<FeatureFlag[], Error>;
}

function AuditBody({ orgId, search, flag, flags }: AuditBodyProps) {
  const canView = usePermission("AUDIT_VIEW", orgId);
  if (flag === "pending") return <LoadingRows />;
  if (flag === "off") return <FlagOff flags={flags} />;
  if (!canView) return <NoAccessState action="view the audit log" />;
  // Mounted only past the gates, so no audit request is sent for a user who may not see the log.
  return <AuditContent orgId={orgId} filters={search} />;
}

/** The flag is off, or its request failed with nothing cached. A failed request can be retried; a flag that is off cannot. */
function FlagOff({ flags }: { flags: UseQueryResult<FeatureFlag[], Error> }) {
  if (flags.isError && flags.data === undefined) {
    return <ErrorState error={failureFeedback(flags.error)} onRetry={() => void flags.refetch()} />;
  }
  return (
    <p className="rounded-card border border-border px-6 py-10 text-center text-sm text-fg-muted">
      The audit log is not available for this organization.
    </p>
  );
}

function AuditContent({ orgId, filters }: { orgId: string; filters: AuditSearch }) {
  const query = useInfiniteQuery(auditQuery(orgId, filters));
  // Rows already on screen stay when a background refetch fails. Only a query with nothing to show gets the other states.
  if (query.data === undefined) {
    if (query.isError) return <AuditError error={query.error} onRetry={() => void query.refetch()} />;
    return <LoadingRows />;
  }
  const events = query.data.pages.flatMap((page) => page.items);
  if (events.length === 0) {
    return <EmptyState icon={ScrollText} title="No audit events match these filters" />;
  }
  return <AuditTable events={events} />;
}

function AuditError({ error, onRetry }: { error: unknown; onRetry: () => void }) {
  // A 403 means the user may not see this org's audit log, which is a permission state, not a failure.
  if (error instanceof AppError && error.status === 403) return <NoAccessState action="view the audit log" />;
  return <ErrorState error={failureFeedback(error)} onRetry={onRetry} />;
}

function LoadingRows() {
  return (
    <div aria-busy="true" className="flex flex-col gap-2">
      <span className="sr-only">Loading audit events…</span>
      {[0, 1, 2].map((index) => (
        <Skeleton key={index} className="h-12" />
      ))}
    </div>
  );
}
