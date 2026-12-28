import { type ReactNode, useId } from "react";
import { Skeleton } from "@/ui";

export interface HealthPanelProps {
  title: string;
  /** True until the first response. The children are not shown then. */
  loading: boolean;
  children?: ReactNode;
}

/** One panel of the health page: a labelled section. Before the first response it shows a skeleton in a busy region. */
export function HealthPanel({ title, loading, children }: HealthPanelProps) {
  const headingId = useId();
  return (
    <section aria-labelledby={headingId} className="flex min-w-0 flex-col gap-3">
      <h2 id={headingId} className="text-base font-medium text-fg">
        {title}
      </h2>
      {loading ? (
        <div aria-busy="true" className="flex flex-col gap-2">
          <span className="sr-only">Loading {title}…</span>
          <Skeleton data-testid="admin-health-skeleton" className="h-24" />
        </div>
      ) : (
        children
      )}
    </section>
  );
}

/** The message for a panel with nothing to list. A paragraph, not an EmptyState, so it adds no heading under the panel's. */
export function PanelNote({ children }: { children: ReactNode }) {
  return <p className="rounded-card border border-border px-6 py-10 text-center text-sm text-fg-muted">{children}</p>;
}
