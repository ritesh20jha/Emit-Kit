import { type ReactNode, type RefObject, useId } from "react";
import { Skeleton } from "@/ui";

export interface HealthPanelProps {
  title: string;
  /** Where focus goes after an action in this panel when its row has gone. The heading takes focus, not the body. */
  headingRef?: RefObject<HTMLHeadingElement | null>;
  /** True until the first response. The children are not shown then. */
  loading: boolean;
  children?: ReactNode;
}

/** One panel of the health page: a labelled section. Before the first response it shows a skeleton in a busy region. */
export function HealthPanel({ title, headingRef, loading, children }: HealthPanelProps) {
  const headingId = useId();
  return (
    <section aria-labelledby={headingId} className="flex min-w-0 flex-col gap-3">
      <h2 ref={headingRef} id={headingId} tabIndex={-1} className="text-base font-medium text-fg">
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
