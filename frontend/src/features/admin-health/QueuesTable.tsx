import { Badge, ErrorState, Table, TBody, Td, Th, THead, Tr } from "@/ui";
import { DLQ_QUEUE, type HealthResponse } from "./api";

type RabbitmqView = HealthResponse["rabbitmq"];
type QueueView = RabbitmqView["queues"][number];

export interface QueuesTableProps {
  rabbitmq: RabbitmqView;
  onRetry: () => void;
}

/** The queues with their depth and consumers. Without RabbitMQ there is no list, only the error and a retry. */
export function QueuesTable({ rabbitmq, onRetry }: QueuesTableProps) {
  if (!rabbitmq.available) {
    return <ErrorState error={{ message: "RabbitMQ is unreachable" }} onRetry={onRetry} />;
  }
  // A stable sort: the dead-letter queue moves to the end and the other queues keep the API's order.
  const queues = [...rabbitmq.queues].sort((a, b) => Number(a.name === DLQ_QUEUE) - Number(b.name === DLQ_QUEUE));
  return (
    <Table label="Queues">
      <THead>
        <Tr>
          <Th>Name</Th>
          <Th className="text-right">Messages</Th>
          <Th className="text-right">Consumers</Th>
        </Tr>
      </THead>
      <TBody>
        {queues.map((queue) => (
          <QueueRow key={queue.name} queue={queue} />
        ))}
      </TBody>
    </Table>
  );
}

function QueueRow({ queue }: { queue: QueueView }) {
  const failed = queue.name === DLQ_QUEUE && queue.messages > 0;
  return (
    <Tr>
      <Td className="font-mono text-xs whitespace-nowrap">{queue.name}</Td>
      <Td className="text-right tabular-nums">
        {failed ? (
          <Badge className="border-status-failed/35 bg-status-failed/8 text-status-failed">{queue.messages}</Badge>
        ) : (
          queue.messages
        )}
      </Td>
      <Td className="text-right tabular-nums">{queue.consumers}</Td>
    </Tr>
  );
}
