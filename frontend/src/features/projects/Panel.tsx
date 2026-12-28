import { type ReactNode, type RefObject, useId } from "react";
import { cn } from "@/lib/utils/cn";

/**
 * A titled block on a project page. Its region is named by the title, so a block can be found by name. A headingRef
 * lets the page move focus to the title when the block's content goes away.
 */
export function Panel({
  title,
  danger = false,
  headingRef,
  children,
}: {
  title: string;
  danger?: boolean;
  headingRef?: RefObject<HTMLHeadingElement | null>;
  children: ReactNode;
}) {
  const titleId = useId();
  return (
    <section
      aria-labelledby={titleId}
      className={cn("flex min-w-0 flex-col gap-3 rounded-card border bg-surface p-4 shadow-raised md:p-5", danger ? "border-status-failed/50" : "border-border")}
    >
      <h2
        id={titleId}
        ref={headingRef}
        tabIndex={headingRef ? -1 : undefined}
        className={cn("text-sm font-semibold", danger ? "text-status-failed" : "text-fg")}
      >
        {title}
      </h2>
      {children}
    </section>
  );
}
