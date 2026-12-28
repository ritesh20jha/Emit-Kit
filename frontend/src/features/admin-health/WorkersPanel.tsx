import { Link } from "@tanstack/react-router";
import { Table, TBody, Td, Th, THead, Tr } from "@/ui";
import type { HealthResponse } from "./api";
import { PanelNote } from "./HealthPanel";

type SandboxTotals = HealthResponse["sandbox"];
type WorkerView = HealthResponse["workers"][number];

export interface WorkersPanelProps {
  sandbox: SandboxTotals;
  workers: WorkerView[];
}

/** The sandbox slot totals, then the workers that report them. The totals show even with no workers, as 0 / 0. */
export function WorkersPanel({ sandbox, workers }: WorkersPanelProps) {
  return (
    <div className="flex min-w-0 flex-col gap-3">
      <dl className="flex flex-wrap items-baseline gap-x-6 gap-y-2">
        <div className="flex items-baseline gap-2">
          <dt className="font-mono text-2xs font-medium tracking-[0.06em] text-fg-subtle uppercase">Sandbox slots</dt>
          <dd className="text-sm font-medium text-fg tabular-nums">
            {sandbox.used} / {sandbox.total}
          </dd>
        </div>
        <div className="flex items-baseline gap-2">
          <dt className="font-mono text-2xs font-medium tracking-[0.06em] text-fg-subtle uppercase">Waiting</dt>
          <dd className="text-sm text-fg tabular-nums">{sandbox.waiting}</dd>
        </div>
      </dl>
      {workers.length === 0 ? (
        <PanelNote>No workers are reporting.</PanelNote>
      ) : (
        <Table label="Workers">
          <THead>
            <Tr>
              <Th>Instance</Th>
              <Th>Host</Th>
              <Th>In-flight runs</Th>
              <Th className="text-right">Slots</Th>
              <Th className="text-right">Waiting for a slot</Th>
            </Tr>
          </THead>
          <TBody>
            {workers.map((worker) => (
              <WorkerRow key={worker.instanceId} worker={worker} />
            ))}
          </TBody>
        </Table>
      )}
    </div>
  );
}

function WorkerRow({ worker }: { worker: WorkerView }) {
  return (
    <Tr>
      <Td className="font-mono text-xs break-all">{worker.instanceId}</Td>
      <Td className="text-xs break-all">{worker.host}</Td>
      <Td>
        <InFlightRuns runIds={worker.inFlightRunIds} />
      </Td>
      <Td className="text-right tabular-nums">
        {worker.sandboxSlotsUsed} / {worker.sandboxSlotsTotal}
      </Td>
      <Td className="text-right tabular-nums">{worker.checksWaitingForSlot}</Td>
    </Tr>
  );
}

/** The run ids this worker is executing, each a link to its run. Wraps inside the cell; a dash when there are none. */
function InFlightRuns({ runIds }: { runIds: string[] }) {
  if (runIds.length === 0) return <span className="text-fg-muted">—</span>;
  return (
    <div className="flex min-w-0 flex-wrap gap-x-3 gap-y-1">
      {runIds.map((runId) => (
        <Link
          key={runId}
          to="/runs/$runId"
          params={{ runId }}
          className="max-w-full font-mono text-xs break-all text-fg underline-offset-4 hover:underline"
        >
          {runId}
        </Link>
      ))}
    </div>
  );
}
