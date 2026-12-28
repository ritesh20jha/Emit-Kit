import { useQuery } from "@tanstack/react-query";
import { Bell } from "lucide-react";
import { type ReactNode, type RefObject, useRef, useState } from "react";
import { membersQuery } from "@/features/members";
import { AppError, failureFeedback } from "@/lib/api/appError";
import { usePermission } from "@/lib/auth/permissions";
import { relativeTime } from "@/lib/utils/dates";
import {
  Badge,
  Button,
  ConfirmDialog,
  EmptyState,
  ErrorState,
  NoAccessState,
  type ResponsiveColumn,
  ResponsiveTable,
  Skeleton,
} from "@/ui";
import { type Channel, channelsQuery, useDeleteChannel, useTestChannel } from "./api";
import { CHANNEL_KIND_LABEL } from "./schemas";

export interface ChannelListProps {
  orgId: string;
  /** Each opener is passed with the action, so the dialog can return focus to it. */
  onAdd: (opener: HTMLElement) => void;
  onEdit: (channel: Channel, opener: HTMLElement) => void;
  /** Where focus goes after a confirmed delete. The row is gone by then; the heading is always there. */
  headingRef: RefObject<HTMLHeadingElement | null>;
}

/** The org's notification channels, for admins. Gates run in order: the permission, then the data. */
export function ChannelList({ orgId, onAdd, onEdit, headingRef }: ChannelListProps) {
  const canManage = usePermission("MEMBER_ROLE_EDIT", orgId);
  // Only one of these runs. Admins read the channels; everyone else gets the admins line from the members list.
  const channels = useQuery({ ...channelsQuery(orgId), enabled: canManage });
  const members = useQuery({ ...membersQuery(orgId), enabled: !canManage });
  const remove = useDeleteChannel(orgId);
  /** The channel whose delete is being confirmed, or null. */
  const [deleting, setDeleting] = useState<Channel | null>(null);
  // Where focus goes when the delete dialog closes: the opener on cancel, the heading after a confirm.
  const returnFocus = useRef<HTMLElement | null>(null);
  const addButton = <Button onClick={(event) => onAdd(event.currentTarget)}>Add channel</Button>;

  function openDelete(channel: Channel, opener: HTMLButtonElement) {
    returnFocus.current = opener;
    setDeleting(channel);
  }

  async function confirmDelete(channel: Channel) {
    try {
      await remove.mutateAsync(channel);
      // The row is gone once the list is read again, so focus goes to the heading, which stays.
      returnFocus.current = headingRef.current;
    } catch {
      // The toast reports the failure. The row stays, so focus stays on its Delete button.
    }
  }

  const rows = channels.data;
  // A 403 means the user may not manage this org's channels. It wins over cached rows.
  const forbidden = isForbidden(channels.error);
  let body: ReactNode;
  if (!canManage) {
    const admins = members.data?.filter((member) => member.role === "ADMIN").map((member) => member.login);
    body = <NoAccessState action="manage notification channels" admins={admins} />;
  } else if (forbidden) {
    body = <NoAccessState action="manage notification channels" />;
  } else if (rows === undefined) {
    body = channels.isError ? (
      <ErrorState error={failureFeedback(channels.error)} onRetry={() => void channels.refetch()} />
    ) : (
      <ChannelListSkeleton />
    );
  } else if (rows.length === 0) {
    body = (
      <EmptyState
        icon={Bell}
        title="No notification channels yet"
        description="Add a channel to get run and publish alerts by email, Slack or Discord."
        action={addButton}
      />
    );
  } else {
    body = (
      <div className="flex flex-col gap-3">
        <div className="flex justify-end">{addButton}</div>
        <ChannelTable channels={rows} orgId={orgId} onEdit={onEdit} onDelete={openDelete} />
      </div>
    );
  }

  return (
    <>
      {body}
      {canManage && deleting && (
        <ConfirmDialog
          open
          onOpenChange={(open) => {
            if (!open) setDeleting(null);
          }}
          title={<span className="wrap-anywhere">{`Delete ${deleting.name}?`}</span>}
          description="Its event rules are removed with it, and it stops receiving notifications at once. This cannot be undone."
          confirmLabel="Delete channel"
          tone="danger"
          onConfirm={() => confirmDelete(deleting)}
          returnFocusRef={returnFocus}
        />
      )}
    </>
  );
}

function isForbidden(error: unknown): boolean {
  return error instanceof AppError && error.status === 403;
}

export function ChannelListSkeleton() {
  return (
    <div aria-busy="true" className="flex flex-col gap-2">
      <span className="sr-only">Loading notification channels…</span>
      {[0, 1, 2].map((index) => (
        <Skeleton key={index} className="h-12" />
      ))}
    </div>
  );
}

interface ChannelTableProps {
  channels: Channel[];
  orgId: string;
  onEdit: (channel: Channel, opener: HTMLElement) => void;
  onDelete: (channel: Channel, opener: HTMLButtonElement) => void;
}

/** A table from 768 px, cards below. Each row's actions are their own component, so each row owns its test mutation. */
function ChannelTable({ channels, orgId, onEdit, onDelete }: ChannelTableProps) {
  const actions = (channel: Channel) => (
    <ChannelActions orgId={orgId} channel={channel} onEdit={onEdit} onDelete={onDelete} />
  );
  const columns: ResponsiveColumn<Channel>[] = [
    { key: "kind", header: "Kind", cell: (channel) => CHANNEL_KIND_LABEL[channel.kind] },
    {
      key: "name",
      header: "Name",
      cell: (channel) => <span className="block min-w-32 font-medium wrap-anywhere">{channel.name}</span>,
    },
    {
      key: "target",
      header: "Target",
      cell: (channel) => (
        <span className="block max-w-xs font-mono text-xs wrap-anywhere text-fg-muted">{channel.target}</span>
      ),
    },
    { key: "status", header: "Status", cell: (channel) => <StatusBadge enabled={channel.enabled} /> },
    { key: "lastError", header: "Last error", cell: (channel) => <LastError channel={channel} /> },
    { key: "actions", header: <span className="sr-only">Actions</span>, cell: actions },
  ];

  return (
    <ResponsiveTable
      label="Notification channels"
      columns={columns}
      rows={channels}
      rowKey={(channel) => channel.id}
      renderCard={(channel) => (
        <div className="flex flex-col gap-2">
          <span className="min-w-0 font-medium break-words text-fg">{channel.name}</span>
          <CardLine label="Kind">{CHANNEL_KIND_LABEL[channel.kind]}</CardLine>
          <CardLine label="Target">
            <span className="max-w-full font-mono text-xs wrap-anywhere">{channel.target}</span>
          </CardLine>
          <CardLine label="Status">
            <StatusBadge enabled={channel.enabled} />
          </CardLine>
          <CardLine label="Last error">
            <LastError channel={channel} />
          </CardLine>
          <div className="flex justify-end">{actions(channel)}</div>
        </div>
      )}
    />
  );
}

interface ChannelActionsProps {
  orgId: string;
  channel: Channel;
  onEdit: (channel: Channel, opener: HTMLElement) => void;
  onDelete: (channel: Channel, opener: HTMLButtonElement) => void;
}

/** The labels start with the visible word and name the channel, so each button says which channel it acts on. */
function ChannelActions({ orgId, channel, onEdit, onDelete }: ChannelActionsProps) {
  const test = useTestChannel(orgId);
  return (
    <span className="inline-flex flex-wrap justify-end gap-1">
      <Button
        variant="ghost"
        size="sm"
        aria-label={`Edit ${channel.name}`}
        onClick={(event) => onEdit(channel, event.currentTarget)}
      >
        Edit
      </Button>
      <Button
        variant="ghost"
        size="sm"
        aria-label={`Send test to ${channel.name}`}
        loading={test.isPending}
        onClick={() => test.mutate(channel)}
      >
        Send test
      </Button>
      <Button
        variant="ghost"
        size="sm"
        aria-label={`Delete ${channel.name}`}
        onClick={(event) => onDelete(channel, event.currentTarget)}
      >
        Delete
      </Button>
    </span>
  );
}

function StatusBadge({ enabled }: { enabled: boolean }) {
  return enabled ? <Badge variant="accent">Enabled</Badge> : <Badge>Disabled</Badge>;
}

/** The last delivery error, wrapped in full, with its age. Nothing is shown when no error is recorded. */
function LastError({ channel }: { channel: Channel }) {
  if (channel.lastError === null) return <span className="text-fg-muted">None</span>;
  return (
    <span className="flex max-w-xs flex-col gap-0.5 text-sm">
      <span className="text-status-failed wrap-anywhere">{channel.lastError}</span>
      {channel.lastErrorAt && (
        <time dateTime={channel.lastErrorAt} className="text-xs text-fg-muted">
          {relativeTime(channel.lastErrorAt)}
        </time>
      )}
    </span>
  );
}

function CardLine({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div className="flex items-center justify-between gap-2 text-sm">
      <span className="text-fg-muted">{label}</span>
      <span className="min-w-0 text-right">{children}</span>
    </div>
  );
}
