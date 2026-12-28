import { type ReactNode, type RefObject } from "react";
import { cn } from "@/lib/utils/cn";
import { Skeleton } from "@/ui";

export interface HealthPanelProps {
  title: string;
  /** Where focus goes after an action in this panel when its row has gone. The heading takes focus, not the body. */
  headingRef?: RefObject<HTMLHeadingElement | null>;
  /** Places the panel in the grid, e.g. across both columns. */
  className?: string;
  /** True until the first response. The children are not shown then. */
  loading: boolean;
  children?: ReactNode;
}

/**
 * One panel of the health page: a heading over its content. Before the first response it shows a skeleton in a busy
 * region. A div rather than a section: a named section beside a named table is a duplicate landmark (axe
 * landmark-unique).
 */
export function HealthPanel({ title, headingRef, className, loading, children }: HealthPanelProps) {
  return (
    <div className={cn("flex min-w-0 flex-col gap-3", className)}>
      <h2 ref={headingRef} tabIndex={-1} className="text-base font-medium text-fg">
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
    </div>
  );
}
