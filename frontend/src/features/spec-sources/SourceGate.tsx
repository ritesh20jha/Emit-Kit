import { Fragment, type ReactNode, useState } from "react";
import { QueryBody } from "@/features/projects";
import { Skeleton } from "@/ui";
import type { SpecSource } from "./api";
import { useSourceSelection } from "./useSourceSelection";

/** A non-default source that resolved, and the project and slug it resolved for. */
interface Held {
  projectId: string;
  slug: string;
  source: SpecSource;
}

/** Holds the place of a page whose source is being read. Screen readers hear it as a busy region. */
function Pending() {
  return (
    <div aria-busy="true">
      <span className="sr-only">Loading the spec sources…</span>
      <Skeleton className="h-12" />
    </div>
  );
}

/**
 * Renders a page once the URL's source is known. The page gets the source (undefined for the default), and it
 * remounts for each source, so no state carries over from one source to the next.
 *
 * Once a non-default source has resolved, the page keeps it for as long as the project and slug stay the same. A later
 * background result that drops the source, or turns the flag off, must not unmount a page with unsaved edits. A new
 * project or slug starts again.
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
  const [held, setHeld] = useState<Held | null>(null);
  const fresh = selection.status === "ready" ? selection.source : undefined;
  const sameKey = held?.projectId === projectId && held.slug === slug;
  let next = sameKey ? held : null;
  // A fresh source with the same id replaces the held one, so an edited name or url shows. Any other result is ignored.
  if (fresh && next?.source !== fresh && (!sameKey || held.source.id === fresh.id)) {
    next = { projectId, slug, source: fresh };
  }
  if (next !== held) setHeld(next);

  if (next) return <Fragment key={next.source.id}>{children(next.source)}</Fragment>;
  if (selection.status === "ready") return <Fragment key={selection.slug}>{children(undefined)}</Fragment>;
  if (selection.status === "blocked") {
    return (
      <QueryBody query={selection.query} label="the spec sources" noAccess="view this project">
        {() => <Pending />}
      </QueryBody>
    );
  }
  // The URL is being replaced with the default source.
  return <Pending />;
}
