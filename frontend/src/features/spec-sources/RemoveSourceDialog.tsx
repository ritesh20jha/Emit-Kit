import { type UseQueryResult, useQuery } from "@tanstack/react-query";
import type { RefObject } from "react";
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

/** The counts line: loading, a failed count with Retry, a 404, or the two counts. */
function UsageLines({ usage, notFound }: { usage: UseQueryResult<SpecSourceUsage, Error>; notFound: boolean }) {
  if (notFound) {
    return <span className="block">This source was not found. It may already have been removed.</span>;
  }
  if (usage.isError && !usage.isFetching) {
    return (
      <span className="block">
        The runs and versions could not be counted.{" "}
        <Button variant="secondary" size="sm" onClick={() => void usage.refetch()}>
          Retry
        </Button>
      </span>
    );
  }
  if (!usage.data) return <span className="block">Counting the runs and versions…</span>;
  return (
    <>
      <span className="mt-1 block font-medium text-fg">{countLabel(usage.data.runs, "run")}</span>
      <span className="block font-medium text-fg">{countLabel(usage.data.versions, "version")}</span>
    </>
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
  const countsReady = usage.isSuccess || notFound;

  async function confirmRemove() {
    try {
      await remove.mutateAsync();
    } catch (error) {
      // The server's message (for example, a run in progress) is shown, not the code's generic line.
      throw failureFeedback(error);
    }
    toast.success("Spec source removed");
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
