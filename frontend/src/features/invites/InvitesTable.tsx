import { formatDate } from "@/lib/utils/dates";
import { Button, type ResponsiveColumn, ResponsiveTable } from "@/ui";
import type { Invite } from "./api";

export interface InvitesTableProps {
  invites: Invite[];
  /** The invite whose resend is in flight. Its Resend stays disabled until the request settles. */
  resendingId?: string;
  onResend: (invite: Invite) => void;
  onCancel: (invite: Invite) => void;
}

/** The pending invites: a table from 768 px, cards below. Each row's buttons name the row's email. */
export function InvitesTable({ invites, resendingId, onResend, onCancel }: InvitesTableProps) {
  // "Expired" comes from the server's flag, not the client clock, so the page and the API agree.
  const expires = (invite: Invite) =>
    invite.expired ? <span className="text-status-failed">Expired</span> : formatDate(invite.expiresAt);

  const actions = (invite: Invite) => (
    <div className="flex justify-end gap-2">
      <Button
        variant="secondary"
        size="sm"
        aria-label={`Resend invite to ${invite.email}`}
        disabled={resendingId === invite.id}
        onClick={() => onResend(invite)}
      >
        Resend
      </Button>
      <Button variant="ghost" size="sm" aria-label={`Cancel invite to ${invite.email}`} onClick={() => onCancel(invite)}>
        Cancel
      </Button>
    </div>
  );

  const columns: ResponsiveColumn<Invite>[] = [
    { key: "email", header: "Email", cell: (invite) => <span className="font-medium text-fg">{invite.email}</span> },
    { key: "role", header: "Role", cell: (invite) => invite.role },
    { key: "expires", header: "Expires", cell: expires },
    { key: "actions", header: <span className="sr-only">Actions</span>, cell: actions },
  ];

  return (
    <ResponsiveTable
      label="Pending invites"
      columns={columns}
      rows={invites}
      rowKey={(invite) => invite.id}
      renderCard={(invite) => (
        <div className="flex flex-col gap-2">
          <span className="font-medium break-all text-fg">{invite.email}</span>
          <div className="flex items-center justify-between gap-2 text-sm">
            <span className="text-fg-muted">Role</span>
            <span>{invite.role}</span>
          </div>
          <div className="flex items-center justify-between gap-2 text-sm">
            <span className="text-fg-muted">Expires</span>
            <span>{expires(invite)}</span>
          </div>
          {actions(invite)}
        </div>
      )}
    />
  );
}
