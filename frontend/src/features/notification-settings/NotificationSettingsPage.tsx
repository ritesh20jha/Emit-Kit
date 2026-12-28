import { type UseQueryResult, useQuery } from "@tanstack/react-query";
import { FileQuestion } from "lucide-react";
import { useMemo, useRef, useState } from "react";
import { membersQuery } from "@/features/members";
import { Panel } from "@/features/projects";
import { failureFeedback } from "@/lib/api/appError";
import { usePermission } from "@/lib/auth/permissions";
import { type FeatureFlag, featuresQueryOptions, useFeatureStatus } from "@/lib/features";
import { EmptyState, ErrorState, NoAccessState } from "@/ui";
import { ChannelDialog } from "./ChannelDialog";
import { ChannelList, ChannelListSkeleton } from "./ChannelList";
import { type Channel, channelsQuery, isForbidden } from "./api";
import { RulesMatrix } from "./RulesMatrix";

export interface NotificationSettingsPageProps {
  orgId: string;
}

type DialogState = { kind: "closed" } | { kind: "add" } | { kind: "edit"; channel: Channel };

/**
 * Notification channels and rules for admins, behind the NOTIFICATIONS flag. Gates run in order: the flag, the
 * permission, then the server's 403. Only after those does any channel or rule read go out.
 */
export function NotificationSettingsPage({ orgId }: NotificationSettingsPageProps) {
  const flag = useFeatureStatus("NOTIFICATIONS", orgId);
  // Read here rather than in a child, so a failed flag request is retried from this one query.
  const flags = useQuery(featuresQueryOptions(orgId));
  const canManage = usePermission("MEMBER_ROLE_EDIT", orgId);
  const on = flag === "on";
  // Only one of these runs. Admins read the channels; everyone else gets the admins line from the members list.
  const channels = useQuery({ ...channelsQuery(orgId), enabled: on && canManage });
  const members = useQuery({ ...membersQuery(orgId), enabled: on && !canManage });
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
  if (!canManage) {
    // The admins line needs the members list, so the state waits for it; a failed list just leaves the line out.
    if (members.isPending) return <ChannelListSkeleton />;
    const admins = members.data?.filter((member) => member.role === "ADMIN").map((member) => member.login);
    return <NoAccessState action="manage notification channels" admins={admins} />;
  }
  if (isForbidden(channels.error)) return <NoAccessState action="manage notification channels" />;

  const openAdd = (from: HTMLElement) => {
    opener.current = from;
    setDialog({ kind: "add" });
  };
  return (
    <div className="flex min-w-0 flex-col gap-4">
      <Panel title="Channels" headingRef={headingRef}>
        <ChannelList
          orgId={orgId}
          headingRef={headingRef}
          onAdd={openAdd}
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
      {channels.data !== undefined && (
        <Panel title="Rules">
          <RulesMatrix orgId={orgId} channels={channels.data} onAdd={openAdd} />
        </Panel>
      )}
    </div>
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
