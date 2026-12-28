import { failureFeedback } from "@/lib/api/appError";
import { ErrorState, PageHeader } from "@/ui";
import { healthQuery } from "./api";
import { DlqPanel } from "./DlqPanel";
import { HealthPanel } from "./HealthPanel";
import { QueuesTable } from "./QueuesTable";
import { QuotaTable } from "./QuotaTable";
import { RefreshFailed } from "./RefreshFailed";
import { usePolledQuery } from "./usePolledQuery";
import { WorkersPanel } from "./WorkersPanel";

/** The operator health page. The route guard lets only platform admins with OPS_HEALTH on reach it. */
export function HealthPage() {
  const { data, failure, refetch } = usePolledQuery(healthQuery);
  // No data and the load failed: one error for the whole page, with a retry, until data arrives.
  const failedFirst = data === undefined && failure !== null;
  return (
    <div className="flex flex-col gap-6">
      <PageHeader title="Health" description="Refreshes every 10 seconds." />
      {failedFirst ? (
        <ErrorState error={failureFeedback(failure)} onRetry={refetch} />
      ) : (
        <>
          {data !== undefined && failure !== null && <RefreshFailed error={failure} />}
          <div className="grid grid-cols-1 gap-4 lg:grid-cols-2 [&>*]:min-w-0">
            <HealthPanel title="Queues" loading={data === undefined}>
              {data && <QueuesTable rabbitmq={data.rabbitmq} onRetry={refetch} />}
            </HealthPanel>
            {/* DOM order matches the visual order: Queues and quota side by side, workers across both columns. */}
            <HealthPanel title="GitHub quota" loading={data === undefined}>
              {data && <QuotaTable readings={data.github} />}
            </HealthPanel>
            <HealthPanel title="Workers" className="lg:col-span-2" loading={data === undefined}>
              {data && <WorkersPanel sandbox={data.sandbox} workers={data.workers} />}
            </HealthPanel>
          </div>
        </>
      )}
      <DlqPanel />
    </div>
  );
}
