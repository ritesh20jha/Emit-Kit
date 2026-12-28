import { useQuery } from "@tanstack/react-query";
import { failureFeedback } from "@/lib/api/appError";
import { ErrorState, PageHeader } from "@/ui";
import { healthQuery } from "./api";
import { HealthPanel } from "./HealthPanel";
import { QueuesTable } from "./QueuesTable";
import { QuotaTable } from "./QuotaTable";
import { WorkersPanel } from "./WorkersPanel";

/** The operator health page. The route guard lets only platform admins with OPS_HEALTH on reach it. */
export function HealthPage() {
  const health = useQuery(healthQuery);
  const data = health.data;
  const retry = () => void health.refetch();
  // No data yet and the first request failed: one error for the whole page, with a retry.
  const failedFirst = data === undefined && health.isError;
  return (
    <div className="flex flex-col gap-6">
      <PageHeader title="Health" description="Refreshes every 10 seconds." />
      {failedFirst ? (
        <ErrorState error={failureFeedback(health.error)} onRetry={retry} />
      ) : (
        <>
          {health.isError && <RefreshFailed error={health.error} />}
          <div className="grid grid-cols-1 gap-4 lg:grid-cols-2 [&>*]:min-w-0">
            <HealthPanel title="Queues" loading={data === undefined}>
              {data && <QueuesTable rabbitmq={data.rabbitmq} onRetry={retry} />}
            </HealthPanel>
            <HealthPanel title="Workers" loading={data === undefined}>
              {data && <WorkersPanel sandbox={data.sandbox} workers={data.workers} />}
            </HealthPanel>
            <HealthPanel title="GitHub quota" loading={data === undefined}>
              {data && <QuotaTable readings={data.github} />}
            </HealthPanel>
          </div>
        </>
      )}
    </div>
  );
}

/** A poll failed after data had loaded. The last data stays on screen; this line says it is not fresh. */
function RefreshFailed({ error }: { error: unknown }) {
  const feedback = failureFeedback(error);
  return (
    <p role="alert" className="rounded-card border border-status-failed/35 bg-status-failed/8 px-4 py-2 text-sm text-fg">
      Could not refresh. Showing the last data received.
      {feedback.code && <code className="ml-2 font-mono text-xs text-fg-muted">{feedback.code}</code>}
    </p>
  );
}
