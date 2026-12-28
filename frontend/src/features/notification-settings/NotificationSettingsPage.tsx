import { type UseQueryResult, useQuery } from "@tanstack/react-query";
import { FileQuestion } from "lucide-react";
import { useMemo, useRef, useState } from "react";
import { Panel } from "@/features/projects";
import { failureFeedback } from "@/lib/api/appError";
import { type FeatureFlag, featuresQueryOptions, useFeatureStatus } from "@/lib/features";
import { EmptyState, ErrorState } from "@/ui";
import { ChannelDialog } from "./ChannelDialog";
import { ChannelList, ChannelListSkeleton } from "./ChannelList";
import type { Channel } from "./api";

export interface NotificationSettingsPageProps {
  orgId: string;
}

type DialogState = { kind: "closed" } | { kind: "add" } | { kind: "edit"; channel: Channel };

/** Notification channels and rules for admins, behind the NOTIFICATIONS flag. Gates run in order: the flag, then the data. */
export function NotificationSettingsPage({ orgId }: NotificationSettingsPageProps) {
  const flag = useFeatureStatus("NOTIFICATIONS", orgId);
  // Read here rather than in a child, so a failed flag request is retried from this one query.
  const flags = useQuery(featuresQueryOptions(orgId));
  const headingRef = useRef<HTMLHeadingElement>(null);
  const [dialog, setDialog] = useState<DialogState>({ kind: "closed" });
  /** The control that opened the dialog. */
  const opener = useRef<HTMLElement | null>(null);
  /**
   * Read when focus is returned, not when the dialog closes: the list re-renders after the close, and the empty
   * state's button is gone by then. The heading is always there.
   */
  const returnFocus = useMemo(
    () => ({
      get current() {
        return opener.current?.isConnected ? opener.current : headingRef.current;
      },
    }),
    [],
  );

  if (flag === "pending") return <ChannelListSkeleton />;
  if (flag === "off") return <FlagOff flags={flags} />;
  return (
    <Panel title="Channels" headingRef={headingRef}>
      <ChannelList
        orgId={orgId}
        headingRef={headingRef}
        onAdd={(from) => {
          opener.current = from;
          setDialog({ kind: "add" });
        }}
        onEdit={(channel, from) => {
          opener.current = from;
          setDialog({ kind: "edit", channel });
        }}
      />
      <ChannelDialog
        orgId={orgId}
        open={dialog.kind !== "closed"}
        channel={dialog.kind === "edit" ? dialog.channel : undefined}
        returnFocusRef={returnFocus}
        onOpenChange={(open) => {
          if (!open) setDialog({ kind: "closed" });
        }}
      />
    </Panel>
  );
}

/** The flag is off, or its request failed with nothing cached. A failed request can be retried; a flag that is off cannot. */
function FlagOff({ flags }: { flags: UseQueryResult<FeatureFlag[], Error> }) {
  if (flags.isError && flags.data === undefined) {
    return <ErrorState error={failureFeedback(flags.error)} onRetry={() => void flags.refetch()} />;
  }
  return (
    <EmptyState
      icon={FileQuestion}
      title="Page not found"
      description="The address may be mistyped, or the page has moved."
    />
  );
}
