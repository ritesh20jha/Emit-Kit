import { Gauge } from "lucide-react";
import { EmptyState, Table, TBody, Td, Th, THead, Tr } from "@/ui";
import { formatDateTime } from "@/lib/utils/dates";
import type { HealthResponse } from "./api";

type QuotaView = HealthResponse["github"][number];

/** The GitHub quota readings the API returns, one per token user. */
export function QuotaTable({ readings }: { readings: QuotaView[] }) {
  if (readings.length === 0) return <EmptyState icon={Gauge} title="No quota readings yet." />;
  return (
    <Table label="GitHub quota">
      <THead>
        <Tr>
          <Th>Token user</Th>
          <Th className="text-right">Remaining</Th>
          <Th>Resets at</Th>
        </Tr>
      </THead>
      <TBody>
        {readings.map((reading) => (
          <Tr key={reading.userId}>
            <Td className="font-mono text-xs whitespace-nowrap">{reading.userId}</Td>
            <Td className="text-right tabular-nums">{reading.remaining}</Td>
            <Td className="whitespace-nowrap">
              <time dateTime={reading.resetAt}>{formatDateTime(reading.resetAt)}</time>
            </Td>
          </Tr>
        ))}
      </TBody>
    </Table>
  );
}
