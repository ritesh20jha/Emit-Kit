import { ChartColumn } from "lucide-react";
import { type ReactNode, useId, useState } from "react";
import { cn } from "@/lib/utils/cn";
import { Button } from "./Button";
import { EmptyState } from "./EmptyState";
import { ErrorState } from "./ErrorState";
import { Skeleton } from "./Skeleton";
import type { FeedbackError } from "./toast";

export type ChartCardState = "loading" | "empty" | "error" | "ready";

export interface ChartTableColumn {
  key: string;
  label: string;
  /** Formats a cell value for display. Defaults to String(value), with null shown as an en dash. */
  format?: (value: number | string | null) => string;
}

export interface ChartCardProps {
  title: string;
  description?: string;
  state: ChartCardState;
  /** Required when state is "error". */
  error?: FeedbackError;
  /** Called by the Retry button in the error state. */
  onRetry?: () => void;
  /** Shown in the empty state. Defaults to "No data for this range." */
  emptyMessage?: string;
  /**
   * The chart: a single Recharts <ResponsiveContainer> child. Rendered when state is "ready" and the table view is off.
   * Charts must set accessibilityLayer={false} on the Recharts chart: the wrapper is role="img", and the
   * "Show as table" view is the accessible alternative.
   */
  chart: ReactNode;
  /** The same data as the chart, rendered as <table> when "Show as table" is on. */
  table: {
    caption: string;
    columns: ChartTableColumn[];
    rows: Array<Record<string, number | string | null>>;
  };
  /** Extra class for the outer card. */
  className?: string;
}

const noop = () => {};

/** A chart with the four data states (loading, empty, error, ready) and a "Show as table" view of the same data. */
export function ChartCard({
  title,
  description,
  state,
  error,
  onRetry,
  emptyMessage,
  chart,
  table,
  className,
}: ChartCardProps) {
  const titleId = useId();
  // Kept across refetches: the toggle is hidden outside the ready state, but the choice survives.
  const [showTable, setShowTable] = useState(false);

  return (
    <section
      aria-labelledby={titleId}
      aria-busy={state === "loading" || undefined}
      className={cn("flex flex-col gap-3 rounded-card border border-border bg-surface p-4 shadow-raised", className)}
    >
      <div className="flex items-start justify-between gap-3">
        <div className="flex min-w-0 flex-col gap-1">
          <h2 id={titleId} className="text-base font-medium text-fg">{title}</h2>
          {description && <p className="text-sm text-fg-muted">{description}</p>}
        </div>
        {state === "ready" && (
          <Button variant="ghost" size="sm" onClick={() => setShowTable((on) => !on)}>
            {showTable ? "Show as chart" : "Show as table"}
          </Button>
        )}
      </div>

      {state === "loading" && <Skeleton data-testid="chart-skeleton" className="h-64 w-full" />}
      {state === "empty" && <EmptyState icon={ChartColumn} title={emptyMessage ?? "No data for this range."} />}
      {state === "error" && (
        <ErrorState error={error ?? { message: "Could not load this chart." }} onRetry={onRetry ?? noop} />
      )}
      {state === "ready" &&
        (showTable ? (
          <ChartDataTable table={table} />
        ) : (
          <div role="img" aria-label={title} className="h-64 w-full min-w-0">
            {chart}
          </div>
        ))}
    </section>
  );
}

function ChartDataTable({ table }: { table: ChartCardProps["table"] }) {
  // Scrolls both ways inside the card: wide tables and long row lists stay within the card's height.
  return (
    <div role="region" aria-label={table.caption} tabIndex={0} className="max-h-64 overflow-auto">
      <table className="w-full text-sm">
        <caption className="text-left text-xs text-fg-muted">{table.caption}</caption>
        <thead>
          <tr className="border-b border-border">
            {table.columns.map((column) => (
              <th key={column.key} scope="col" className="px-2 py-1.5 text-left font-medium text-fg-muted">
                {column.label}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {table.rows.map((row, rowIndex) => (
            <tr key={rowIndex} className="border-b border-border last:border-0">
              {table.columns.map((column, columnIndex) => {
                const value = row[column.key] ?? null;
                const text = column.format ? column.format(value) : value === null ? "–" : String(value);
                return columnIndex === 0 ? (
                  <th key={column.key} scope="row" className="px-2 py-1.5 text-left font-normal text-fg">
                    {text}
                  </th>
                ) : (
                  <td key={column.key} className="px-2 py-1.5 text-fg tabular-nums">
                    {text}
                  </td>
                );
              })}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
