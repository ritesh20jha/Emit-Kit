import { type UseQueryResult, useQuery } from "@tanstack/react-query";
import { Mail } from "lucide-react";
import { type ReactNode, useRef, useState } from "react";
import { membersQuery } from "@/features/members";
import { AppError, failureFeedback } from "@/lib/api/appError";
import { usePermission } from "@/lib/auth/permissions";
import { type FeatureFlag, featuresQueryOptions, useFeatureStatus } from "@/lib/features";
import { Button, ConfirmDialog, EmptyState, ErrorState, NoAccessState, Skeleton, toast } from "@/ui";
import { type Invite, invitesQuery, useCancelInvite } from "./api";
import { InviteDialog } from "./InviteDialog";
import { InvitesTable } from "./InvitesTable";

export interface InvitesPageProps {
  orgId: string;
}

/**
 * The org's pending invites, for admins: send, resend and cancel. Gates run in order: the flag, then the permission,
 * then the data. No invites request is sent before the first two pass.
 */
export function InvitesPage({ orgId }: InvitesPageProps) {
  const flag = useFeatureStatus("INVITES", orgId);
  const canManage = usePermission("MEMBER_ROLE_EDIT", orgId);
  // Read here rather than in a child: a child that mounts after a failure would refetch the failed flag request again.
  const flags = useQuery(featuresQueryOptions(orgId));
  if (flag === "pending") return <LoadingRows />;
  if (flag === "off") return <FlagOff flags={flags} />;
  if (!canManage) return <NoAccess orgId={orgId} />;
  return <InvitesSection orgId={orgId} />;
}

/** The flag is off, or its request failed with nothing cached. A failed request can be retried; a flag that is off cannot. */
function FlagOff({ flags }: { flags: UseQueryResult<FeatureFlag[], Error> }) {
  if (flags.isError && flags.data === undefined) {
    return <ErrorState error={failureFeedback(flags.error)} onRetry={() => void flags.refetch()} />;
  }
  return <EmptyState icon={Mail} title="Invites are not available for this organization." />;
}

/** A member who may not manage invites. The org admins to ask come from the members list, read only here. */
function NoAccess({ orgId }: { orgId: string }) {
  const members = useQuery(membersQuery(orgId));
  const admins = members.data?.filter((member) => member.role === "ADMIN").map((member) => member.login);
  return <NoAccessState action="manage invites" admins={admins} />;
}

/** The list and its four states, the invite dialog, and the cancel confirmation. Mounted only past the gates. */
function InvitesSection({ orgId }: { orgId: string }) {
  const query = useQuery(invitesQuery(orgId));
  const cancel = useCancelInvite(orgId);
  const [inviting, setInviting] = useState(false);
  /** The invite whose cancellation is being confirmed, or null. */
  const [cancelling, setCancelling] = useState<Invite | null>(null);
  /** Where focus goes when the cancel dialog closes: the row's Cancel after a dismissal, the Invite button after a cancel. */
  const cancelReturn = useRef<HTMLElement | null>(null);
  // The header button outlives every row, so it is where focus goes when a dialog closes.
  const inviteButton = useRef<HTMLButtonElement>(null);

  // A 403 is a permission answer, not a failure: it shows the same NoAccessState as the gate, with no Retry.
  if (query.isError && isForbidden(query.error)) return <NoAccess orgId={orgId} />;

  let body: ReactNode;
  if (query.isPending) {
    body = <LoadingRows />;
  } else if (query.isError) {
    body = <ErrorState error={failureFeedback(query.error)} onRetry={() => void query.refetch()} />;
  } else if (query.data.length === 0) {
    body = (
      <EmptyState
        icon={Mail}
        title="No pending invites"
        description="Invite someone by email. They join with the role you choose."
        action={<Button onClick={() => setInviting(true)}>Invite someone</Button>}
      />
    );
  } else {
    body = (
      <InvitesTable
        orgId={orgId}
        invites={query.data}
        onCancel={(invite, opener) => {
          cancelReturn.current = opener;
          setCancelling(invite);
        }}
      />
    );
  }

  return (
    <div className="flex flex-col gap-4">
      <div className="flex items-center justify-between gap-3">
        <h2 className="text-base font-medium text-fg">Pending invites</h2>
        <Button ref={inviteButton} onClick={() => setInviting(true)}>
          Invite
        </Button>
      </div>
      {body}
      <InviteDialog open={inviting} onOpenChange={setInviting} orgId={orgId} returnFocusRef={inviteButton} />
      {cancelling && (
        <ConfirmDialog
          open
          onOpenChange={(open) => {
            if (open) return;
            // A refetch can remove the row while the dialog is open. Its Cancel button is then gone, so focus goes to Invite.
            if (!cancelReturn.current?.isConnected) cancelReturn.current = inviteButton.current;
            setCancelling(null);
          }}
          title={`Cancel invite to ${cancelling.email}?`}
          description="The invite link stops working. You can send a new invite later."
          confirmLabel="Cancel invite"
          cancelLabel="Keep invite"
          tone="danger"
          onConfirm={async () => {
            try {
              await cancel.mutateAsync(cancelling.id);
            } catch (error) {
              // The server's message is shown in the dialog, not the code's generic line.
              throw failureFeedback(error);
            }
            // The row goes once the list is read again, so a confirmed cancel sends focus to the Invite button.
            cancelReturn.current = inviteButton.current;
            toast.success("Invite cancelled");
          }}
          returnFocusRef={cancelReturn}
        />
      )}
    </div>
  );
}

function isForbidden(error: unknown): boolean {
  return error instanceof AppError && error.status === 403;
}

function LoadingRows() {
  return (
    <div aria-busy="true" className="flex flex-col gap-2">
      <span className="sr-only">Loading invites…</span>
      {[0, 1, 2].map((index) => (
        <Skeleton key={index} className="h-12" />
      ))}
    </div>
  );
}
