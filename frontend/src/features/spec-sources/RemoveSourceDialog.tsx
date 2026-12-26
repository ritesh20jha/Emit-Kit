import { type UseQueryResult, useQuery } from "@tanstack/react-query";
import type { ReactNode, RefObject } from "react";
import { AppError, failureFeedback } from "@/lib/api/appError";
import { Button, ConfirmDialog, toast } from "@/ui";
import type { SpecSource } from "./api";
import { type SpecSourceUsage, specSourceUsageQuery, useDeleteSpecSource } from "./sources-api";

export interface RemoveSourceDialogProps {
  source: SpecSource;
  projectId: string;
  /** Called on cancel, and after the removal (or a 404, which means the source is already gone). */
  onOpenChange: (open: boolean) => void;
  /** Takes focus when the dialog closes (see DialogFrame). */
  returnFocusRef: RefObject<HTMLElement | null>;
}

/** "No runs", "1 run" or "3 runs". Zero reads as words, not as a number. */
function countLabel(count: number, noun: "run" | "version"): string {
  if (count === 0) return `No ${noun}s`;
  return `${count} ${count === 1 ? noun : `${noun}s`}`;
}

/**
 * The counts line, in one live region that stays mounted, so a screen reader hears each change. It shows loading, a
 * failed count with Retry, a 404, or the two counts.
 */
function UsageLines({ usage, notFound }: { usage: UseQueryResult<SpecSourceUsage, Error>; notFound: boolean }) {
  let content: ReactNode;
  if (usage.data) {
    content = (
      <>
        <span className="mt-1 block font-medium text-fg">{countLabel(usage.data.runs, "run")}</span>
        <span className="block font-medium text-fg">{countLabel(usage.data.versions, "version")}</span>
      </>
    );
  } else if (notFound) {
    content = "This source was not found. It may already have been removed.";
  } else if (usage.errorUpdatedAt > 0) {
    // A refetch of a query with no data goes back to pending and clears its error, so Retry is kept by the failure
    // time, not by isError. It stays mounted, and shows a spinner while the count is read again.
    content = (
      <>
        The runs and versions could not be counted.{" "}
        <Button variant="secondary" size="sm" loading={usage.isFetching} onClick={() => void usage.refetch()}>
          Retry
        </Button>
      </>
    );
  } else {
    content = "Counting the runs and versions…";
  }
  return (
    <span aria-live="polite" className="block">
      {content}
    </span>
  );
}

/**
 * Confirms the removal of a non-default source, with its runs and versions counted first. Mount it only while it is
 * open: the counts are read on mount, and an unmounted dialog keeps no count for the next open.
 */
export function RemoveSourceDialog({ source, projectId, onOpenChange, returnFocusRef }: RemoveSourceDialogProps) {
  const usage = useQuery(specSourceUsageQuery(source.id));
  const remove = useDeleteSpecSource(source.id, projectId);
  // Confirm waits for the counts. A source already gone (404) may be confirmed, since the removal only tidies the list.
  const notFound = usage.error instanceof AppError && usage.error.status === 404;
  // The counts stay usable after a failed background refresh, so confirm does not die while they are on screen.
  const countsReady = usage.data !== undefined || notFound;

  async function confirmRemove() {
    let removed: boolean;
    try {
      removed = await remove.mutateAsync();
    } catch (error) {
      // The server's message (for example, a run in progress) is shown, not the code's generic line.
      throw failureFeedback(error);
    }
    if (removed) toast.success("Spec source removed");
    else toast.info("This spec source is no longer available");
  }

  return (
    <ConfirmDialog
      open
      onOpenChange={onOpenChange}
      title={`Remove ${source.name}?`}
      description={
        <>
          <span className="block">Its runs and versions are removed too. This cannot be undone.</span>
          <UsageLines usage={usage} notFound={notFound} />
        </>
      }
      confirmLabel="Remove source"
      tone="danger"
      confirmDisabled={!countsReady}
      onConfirm={confirmRemove}
      returnFocusRef={returnFocusRef}
    />
  );
}
