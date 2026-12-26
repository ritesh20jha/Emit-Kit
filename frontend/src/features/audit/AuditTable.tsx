import type { ReactNode } from "react";
import { CodeBlock, type ResponsiveColumn, ResponsiveTable } from "@/ui";
import type { AuditEventView } from "./api";

/** The audit rows: a table from 768 px, cards below. Metadata folds away, so a row stays short. */
export function AuditTable({ events }: { events: AuditEventView[] }) {
  return (
    <ResponsiveTable
      label="Audit events"
      columns={COLUMNS}
      rows={events}
      rowKey={(event) => event.id}
      renderCard={(event) => (
        <div className="flex flex-col gap-2 text-sm">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <CreatedAt event={event} />
            <ActionName event={event} />
          </div>
          <CardRow label="Actor">
            <Actor event={event} />
          </CardRow>
          <CardRow label="Target">
            <Target event={event} />
          </CardRow>
          <CardRow label="Metadata" stacked>
            <Metadata event={event} fill />
          </CardRow>
        </div>
      )}
    />
  );
}

const COLUMNS: ResponsiveColumn<AuditEventView>[] = [
  { key: "time", header: "Time", cell: (event) => <CreatedAt event={event} /> },
  { key: "actor", header: "Actor", cell: (event) => <Actor event={event} /> },
  { key: "action", header: "Action", cell: (event) => <ActionName event={event} /> },
  { key: "target", header: "Target", cell: (event) => <Target event={event} /> },
  { key: "metadata", header: "Metadata", cell: (event) => <Metadata event={event} /> },
];

/**
 * One labelled line of a card, the label on the left as MembersTable's cards do. A stacked row puts the content
 * under the label, at the card's full width, for content that can be wider than the card.
 */
function CardRow({ label, stacked = false, children }: { label: string; stacked?: boolean; children: ReactNode }) {
  return (
    <div className={stacked ? "flex flex-col gap-1" : "flex items-start justify-between gap-2"}>
      <span className="text-fg-muted">{label}</span>
      {children}
    </div>
  );
}

/** Local time for reading; the UTC instant the row was stored with is in the title. */
function CreatedAt({ event }: { event: AuditEventView }) {
  return (
    <time dateTime={event.createdAt} title={event.createdAt} className="text-fg-muted">
      {new Date(event.createdAt).toLocaleString()}
    </time>
  );
}

/** The actor type, then the id when there is one. A system event has no id, so only its type shows. */
function Actor({ event }: { event: AuditEventView }) {
  return (
    <span className="inline-flex flex-wrap items-center gap-2 text-sm">
      <span className="text-fg">{event.actorType}</span>
      {event.actorId !== null && <span className="font-mono text-fg-muted">{event.actorId}</span>}
    </span>
  );
}

function ActionName({ event }: { event: AuditEventView }) {
  return <span className="font-mono text-sm text-fg">{event.action}</span>;
}

/** The target type and id, or a dash when the event has neither. */
function Target({ event }: { event: AuditEventView }) {
  const target = [event.targetType, event.targetId].filter(Boolean).join(" ");
  if (target === "") return <span className="text-fg-muted">—</span>;
  return <span className="font-mono text-sm text-fg">{target}</span>;
}

/**
 * Empty metadata is a dash. Otherwise the JSON sits behind a disclosure that starts closed. The name says which event it is.
 * In a card, `fill` gives the disclosure the card's width, so the JSON scrolls inside the card instead of pushing past it.
 */
function Metadata({ event, fill = false }: { event: AuditEventView; fill?: boolean }) {
  if (Object.keys(event.metadata).length === 0) return <span className="text-fg-muted">—</span>;
  const name = `Metadata for ${event.action} at ${event.createdAt}`;
  return (
    <details aria-label={name} className={fill ? "min-w-0 w-full text-sm" : "text-sm"}>
      <summary className="cursor-pointer text-fg-muted hover:text-fg">Metadata</summary>
      <div className="mt-2">
        <CodeBlock code={JSON.stringify(event.metadata, null, 2)} language="json" label={name} />
      </div>
    </details>
  );
}
