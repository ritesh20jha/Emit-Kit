import { type UseQueryResult, useInfiniteQuery, useQuery } from "@tanstack/react-query";
import { Download, ScrollText } from "lucide-react";
import { AppError, failureFeedback } from "@/lib/api/appError";
import { usePermission } from "@/lib/auth/permissions";
import { type FeatureFlag, featuresQueryOptions, type FeatureStatus, useFeatureStatus } from "@/lib/features";
import { Button, buttonClasses, EmptyState, ErrorState, NoAccessState, PageHeader, Skeleton } from "@/ui";
import { type AuditEventView, auditExportHref, auditQuery } from "./api";
import { AuditFilterBar } from "./AuditFilterBar";
import { AuditTable } from "./AuditTable";
import { type AuditSearch, isRangeValid } from "./schemas";

export interface AuditPageProps {
  orgId: string;
  search: AuditSearch;
  /** Writes the next search. The route turns it into the URL. */
  onSearchChange: (next: AuditSearch, options: { replace: boolean }) => void;
}

/** The org's audit log, for admins. Gates run in order: the flag, then the permission, then the data. */
export function AuditPage({ orgId, search, onSearchChange }: AuditPageProps) {
  const flag = useFeatureStatus("AUDIT_LOG", orgId);
  const canView = usePermission("AUDIT_VIEW", orgId);
  // Read here rather than in a child: a child that mounts after a failure would refetch the failed flag request again.
  const flags = useQuery(featuresQueryOptions(orgId));
  // An inverted range has no export: the API would answer 400.
  const exportable = flag === "on" && canView && isRangeValid(search);
  return (
    <div className="flex flex-col gap-6">
      <PageHeader
        title="Audit log"
        description="Admin actions and changes in this organization, newest first."
        actions={
          exportable && (
            <a href={auditExportHref(orgId, search)} download className={buttonClasses("secondary", "md")}>
              <Download aria-hidden="true" className="size-3.5" />
              Export CSV
            </a>
          )
        }
      />
      <AuditBody orgId={orgId} search={search} onSearchChange={onSearchChange} flag={flag} flags={flags} canView={canView} />
    </div>
  );
}

interface AuditBodyProps extends AuditPageProps {
  flag: FeatureStatus;
  flags: UseQueryResult<FeatureFlag[], Error>;
  canView: boolean;
}

function AuditBody({ orgId, search, onSearchChange, flag, flags, canView }: AuditBodyProps) {
  if (flag === "pending") return <LoadingRows />;
  if (flag === "off") return <FlagOff flags={flags} />;
  if (!canView) return <NoAccessState action="view the audit log" />;
  // Mounted only past the gates, so no audit request is sent for a user who may not see the log.
  return (
    <div className="flex flex-col gap-4">
      <AuditFilterBar search={search} onSearchChange={onSearchChange} />
      <AuditResults orgId={orgId} search={search} />
    </div>
  );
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

function AuditResults({ orgId, search }: { orgId: string; search: AuditSearch }) {
  const query = useInfiniteQuery(auditQuery(orgId, search));
  if (!isRangeValid(search)) {
    return (
      <p role="alert" className="rounded-card border border-border px-6 py-10 text-center text-sm text-fg">
        From must be on or before To
      </p>
    );
  }
  // A 403 means the user may not see this org's audit log, which is a permission state, not a failure. It wins over cached rows.
  if (query.isError && isForbidden(query.error)) return <NoAccessState action="view the audit log" />;
  if (query.data === undefined) {
    if (query.isError) return <ErrorState error={failureFeedback(query.error)} onRetry={() => void query.refetch()} />;
    return <LoadingRows />;
  }
  const events: AuditEventView[] = query.data.pages.flatMap((page) => page.items);
  if (events.length === 0) {
    return <EmptyState icon={ScrollText} title="No audit events match these filters" />;
  }
  // Rows stay on screen when a later page or a background refetch fails. Only a failed next page says so here.
  return (
    <div className="flex flex-col gap-4">
      <AuditTable events={events} />
      {query.isFetchNextPageError && <NextPageError error={query.error} />}
      {query.hasNextPage && (
        <div className="flex justify-center">
          <Button variant="secondary" loading={query.isFetchingNextPage} onClick={() => void query.fetchNextPage()}>
            Load more
          </Button>
        </div>
      )}
    </div>
  );
}

/** A next page that failed. Load more is the retry, so the message says so. */
function NextPageError({ error }: { error: unknown }) {
  const feedback = failureFeedback(error);
  return (
    <div role="alert" className="flex flex-col items-center gap-1 text-center text-sm text-fg">
      <p>{feedback.message}</p>
      <p>Load more to try again.</p>
      {feedback.code && <code className="font-mono text-xs text-fg-muted">{feedback.code}</code>}
    </div>
  );
}

function isForbidden(error: unknown): boolean {
  return error instanceof AppError && error.status === 403;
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
