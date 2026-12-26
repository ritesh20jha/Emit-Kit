import { Fragment, type ReactNode } from "react";
import { QueryBody } from "@/features/projects";
import { Skeleton } from "@/ui";
import type { SpecSource } from "./api";
import { useSourceSelection } from "./useSourceSelection";

/**
 * Renders a page once the URL's source is known. The page gets the source (undefined for the default), and it
 * remounts for each source, so no state carries over from one source to the next.
 */
export function SourceGate({
  projectId,
  slug,
  children,
}: {
  projectId: string;
  slug: string;
  children: (source: SpecSource | undefined) => ReactNode;
}) {
  const selection = useSourceSelection(projectId, slug);
  if (selection.status === "ready") return <Fragment key={selection.slug}>{children(selection.source)}</Fragment>;
  if (selection.status === "blocked") {
    return (
      <QueryBody query={selection.query} label="the spec sources" noAccess="view this project">
        {() => <Skeleton className="h-12" />}
      </QueryBody>
    );
  }
  // The URL is being replaced with the default source.
  return <Skeleton className="h-12" />;
}
