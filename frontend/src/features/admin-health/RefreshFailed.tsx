import { failureFeedback } from "@/lib/api/appError";

/** A poll failed after data had loaded. The last data stays on screen; this line says it is not fresh. */
export function RefreshFailed({ error }: { error: unknown }) {
  const feedback = failureFeedback(error);
  return (
    <p role="alert" className="rounded-card border border-status-failed/35 bg-status-failed/8 px-4 py-2 text-sm text-fg">
      Could not refresh. Showing the last data received.
      {feedback.code && <code className="ml-2 font-mono text-xs text-fg-muted">{feedback.code}</code>}
    </p>
  );
}
