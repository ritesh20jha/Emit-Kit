import { Link } from "@tanstack/react-router";
import { Inbox } from "lucide-react";
import { useRef, useState } from "react";
import { AppError, failureFeedback } from "@/lib/api/appError";
import { Button, ConfirmDialog, EmptyState, ErrorState, Table, TBody, Td, Th, THead, Tr } from "@/ui";
import { DLQ_QUEUE, type DlqMessageView, dlqQuery, useDiscardDlq, useRequeueDlq } from "./api";
import { HealthPanel } from "./HealthPanel";
import { RefreshFailed } from "./RefreshFailed";
import { usePolledQuery } from "./usePolledQuery";

type ActionKind = "requeue" | "discard";

/** The first 8 characters of a message id: what the list and the dialogs name the message by. */
const shortId = (messageId: string) => messageId.slice(0, 8);

/** The action being confirmed. The message is copied in, so a poll that drops its row does not break the dialog. */
interface DlqAction {
  kind: ActionKind;
  message: DlqMessageView;
  opener: HTMLButtonElement;
}

const COPY: Record<ActionKind, { title: string; description: string; confirm: string }> = {
  requeue: {
    title: "Requeue this job?",
    description: "It goes back on the generation queue with its original payload.",
    confirm: "Requeue",
  },
  discard: {
    title: "Discard this job?",
    description: "It is removed from the queue and not run again. This cannot be undone.",
    confirm: "Discard",
  },
};

/**
 * The dead-letter queue with requeue and discard for each message. It loads and fails on its own, apart from the
 * health panels, and its dialog state lives here rather than in a row.
 */
export function DlqPanel() {
  const { data, failure, refetch } = usePolledQuery(dlqQuery(DLQ_QUEUE));
  const requeue = useRequeueDlq();
  const discard = useDiscardDlq();
  const headingRef = useRef<HTMLHeadingElement>(null);
  const [action, setAction] = useState<DlqAction | null>(null);
  // Where focus goes when the dialog closes. Set just before it closes.
  const returnFocus = useRef<HTMLElement | null>(null);
  // Set when the action ran, or the message was already gone: its row goes, so focus must not go back to it.
  const rowGone = useRef(false);

  function openAction(kind: ActionKind, message: DlqMessageView, opener: HTMLButtonElement) {
    rowGone.current = false;
    setAction({ kind, message, opener });
  }

  /** Waits for the request, so the dialog stays pending (and a second click is ignored) until it settles. */
  async function confirm(current: DlqAction) {
    const mutation = current.kind === "requeue" ? requeue : discard;
    try {
      await mutation.mutateAsync({ messageId: current.message.messageId });
      rowGone.current = true;
    } catch (error) {
      // The hook has toasted. A 404 means the message has left the queue, so its row goes too.
      rowGone.current = error instanceof AppError && error.status === 404;
    }
  }

  /** Any close, cancel or success. Focus goes to the opener while its row is still there, otherwise to the heading. */
  function closeDialog(open: boolean) {
    if (open || action === null) return;
    returnFocus.current = rowGone.current || !action.opener.isConnected ? headingRef.current : action.opener;
    setAction(null);
  }

  return (
    <>
      <HealthPanel title="Dead-letter queue" headingRef={headingRef} loading={data === undefined && failure === null}>
        {data === undefined ? (
          failure !== null && <ErrorState error={failureFeedback(failure)} onRetry={refetch} />
        ) : (
          <>
            {failure !== null && <RefreshFailed error={failure} />}
            {data.messages.length === 0 ? (
              <EmptyState icon={Inbox} title="The dead-letter queue is empty." />
            ) : (
              <>
                <MessagesTable messages={data.messages} onAction={openAction} />
                {data.truncated && <p className="text-sm text-fg-muted">Showing the first 50 messages.</p>}
              </>
            )}
          </>
        )}
      </HealthPanel>
      {action && (
        <ConfirmDialog
          open
          onOpenChange={closeDialog}
          title={COPY[action.kind].title}
          description={
            // Phrasing content only: Radix renders the description as a <p>.
            <>
              {COPY[action.kind].description}{" "}
              <span>
                Message <code className="font-mono text-xs">{shortId(action.message.messageId)}</code>
                {action.message.runId && (
                  <>
                    , run <code className="font-mono text-xs">{action.message.runId}</code>
                  </>
                )}
                .
              </span>
            </>
          }
          confirmLabel={COPY[action.kind].confirm}
          tone={action.kind === "discard" ? "danger" : "default"}
          onConfirm={() => confirm(action)}
          returnFocusRef={returnFocus}
        />
      )}
    </>
  );
}

interface MessagesTableProps {
  messages: DlqMessageView[];
  onAction: (kind: ActionKind, message: DlqMessageView, opener: HTMLButtonElement) => void;
}

/** The table scrolls inside its own region, so the actions stay reachable at a 360 px width. */
function MessagesTable({ messages, onAction }: MessagesTableProps) {
  return (
    <Table label="Dead-letter queue">
      <THead>
        <Tr>
          <Th>Message</Th>
          <Th>Run</Th>
          <Th>Reason</Th>
          <Th className="text-right">Deaths</Th>
          <Th>Actions</Th>
        </Tr>
      </THead>
      <TBody>
        {messages.map((message) => (
          <MessageRow key={message.messageId} message={message} onAction={onAction} />
        ))}
      </TBody>
    </Table>
  );
}

function MessageRow({ message, onAction }: { message: DlqMessageView } & Pick<MessagesTableProps, "onAction">) {
  // The button labels name the message by the same 8 characters the row shows.
  const short = shortId(message.messageId);
  return (
    <Tr>
      <Td className="font-mono text-xs whitespace-nowrap">{short}</Td>
      <Td>
        {message.runId ? (
          <Link to="/runs/$runId" params={{ runId: message.runId }} className="font-mono text-xs whitespace-nowrap text-fg underline-offset-4 hover:underline">
            {message.runId}
          </Link>
        ) : (
          <span className="text-fg-muted">—</span>
        )}
      </Td>
      <Td className="text-xs whitespace-nowrap">{message.deathReason ?? <span className="text-fg-muted">—</span>}</Td>
      <Td className="text-right tabular-nums">{message.deathCount}</Td>
      <Td className="whitespace-nowrap">
        <div className="flex gap-1">
          <Button
            variant="ghost"
            size="sm"
            aria-label={`Requeue message ${short}`}
            onClick={(event) => onAction("requeue", message, event.currentTarget)}
          >
            Requeue
          </Button>
          <Button
            variant="ghost"
            size="sm"
            aria-label={`Discard message ${short}`}
            onClick={(event) => onAction("discard", message, event.currentTarget)}
          >
            Discard
          </Button>
        </div>
      </Td>
    </Tr>
  );
}
