import { formatDate } from "@/lib/utils/dates";
import { Badge, Button, type ResponsiveColumn, ResponsiveTable, StatusPill } from "@/ui";
import type { SpecSource } from "./api";
import { KIND_LABEL } from "./sources-schemas";

export interface SourceListProps {
  sources: SpecSource[];
  /** Adds an Edit button to each row it allows. Omit it for a read-only list. The opener is the button clicked. */
  onEdit?: (source: SpecSource, opener: HTMLButtonElement) => void;
  /** Whether a row gets Edit. Every row does by default. */
  isEditable?: (source: SpecSource) => boolean;
  /** Adds a Remove button to each row but the default source. Omit it where removal is not allowed. */
  onRemove?: (source: SpecSource, opener: HTMLButtonElement) => void;
}

/** The project's spec sources: a table from 768px up, cards below. Each row shows the source's last fetch. */
export function SourceList({ sources, onEdit, isEditable = () => true, onRemove }: SourceListProps) {
  const columns: ResponsiveColumn<SpecSource>[] = [
    { key: "name", header: "Name", cell: (source) => <SourceName source={source} /> },
    { key: "slug", header: "Slug", cell: (source) => <span className="font-mono break-words">{source.slug}</span> },
    { key: "kind", header: "Kind", cell: (source) => KIND_LABEL[source.kind] },
    {
      key: "location",
      header: "Path or URL",
      cell: (source) => <span className="font-mono break-all">{(source.kind === "URL" ? source.url : source.specPath) ?? "None"}</span>,
    },
    {
      key: "suffix",
      header: "Package suffix",
      cell: (source) => (source.packageSuffix ? <span className="font-mono break-words">{source.packageSuffix}</span> : <span className="text-fg-muted">None</span>),
    },
    { key: "lastFetch", header: "Last fetch", cell: (source) => <LastFetch source={source} /> },
  ];
  if (onEdit || onRemove) {
    columns.push({
      key: "actions",
      header: <span className="sr-only">Actions</span>,
      cell: (source) => {
        const edit = onEdit !== undefined && isEditable(source);
        const remove = onRemove !== undefined && !source.isDefault;
        if (!edit && !remove) return null;
        return (
          <div className="flex gap-1 whitespace-nowrap">
            {edit && (
              // The label starts with the visible word, so the name says which source the button edits.
              <Button variant="ghost" size="sm" aria-label={`Edit ${source.name}`} onClick={(event) => onEdit(source, event.currentTarget)}>
                Edit
              </Button>
            )}
            {remove && (
              <Button variant="ghost" size="sm" aria-label={`Remove ${source.name}`} onClick={(event) => onRemove(source, event.currentTarget)}>
                Remove
              </Button>
            )}
          </div>
        );
      },
    });
  }

  return (
    <ResponsiveTable
      label="Spec sources list"
      columns={columns}
      rows={sources}
      rowKey={(source) => source.id}
      renderCard={(source) => (
        <dl className="flex flex-col gap-2 text-sm">
          {columns.flatMap((column) => {
            // A cell with nothing in it (no actions for this row) gets no entry, not an empty one.
            const content = column.cell(source);
            if (!content) return [];
            return [
              <div key={column.key} className="flex min-w-0 flex-col gap-0.5">
                <dt className="text-fg-muted">{column.header}</dt>
                <dd className="min-w-0">{content}</dd>
              </div>,
            ];
          })}
        </dl>
      )}
    />
  );
}

function SourceName({ source }: { source: SpecSource }) {
  return (
    <span className="flex min-w-0 flex-wrap items-center gap-2">
      <span className="font-medium break-words text-fg">{source.name}</span>
      {source.isDefault && <Badge>Default</Badge>}
    </span>
  );
}

function LastFetch({ source }: { source: SpecSource }) {
  if (!source.lastFetch) return <span className="text-fg-muted">Never run</span>;
  return (
    <span className="flex flex-wrap items-center gap-2">
      <StatusPill status={source.lastFetch.status} />
      <time dateTime={source.lastFetch.at} className="text-fg-muted">
        {formatDate(source.lastFetch.at)}
      </time>
    </span>
  );
}
