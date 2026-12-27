import { useQuery } from "@tanstack/react-query";
import { Users } from "lucide-react";
import { type ReactNode, useRef, useState } from "react";
import { failureFeedback } from "@/lib/api/appError";
import { usePermission } from "@/lib/auth/permissions";
import { useFeature } from "@/lib/features";
import { ConfirmDialog, EmptyState, ErrorState, NoAccessState, PageHeader, Skeleton } from "@/ui";
import { type Member, membersQuery, useChangeRole, useRemoveMember } from "./api";
import { MembersTable } from "./MembersTable";

export interface MembersPageProps {
  orgId: string;
}

/** What the confirmation says about a member's return, chosen by how the role was set. The toast follows the server. */
const RETURN_NOTE: Record<Member["roleSource"], string> = {
  SYNC: "They come back on the next GitHub sync if they are still in the organization.",
  MANUAL: "They lose access now.",
};

/**
 * Members of one org with the four states. Only admins can change roles, and only admins can remove a member while
 * INVITES is on for the org. Everyone else reads them.
 */
export function MembersPage({ orgId }: MembersPageProps) {
  const query = useQuery(membersQuery(orgId));
  const canEditRoles = usePermission("MEMBER_ROLE_EDIT", orgId);
  // Called unconditionally, as hooks must be. The flag only decides whether Remove shows.
  const invitesOn = useFeature("INVITES", orgId);
  const canRemove = canEditRoles && invitesOn;
  const changeRole = useChangeRole(orgId);
  const removeMember = useRemoveMember(orgId);
  /** The member whose removal is being confirmed, or null. */
  const [pending, setPending] = useState<Member | null>(null);
  // The removed row unmounts with the button that opened the confirmation, so focus returns to the page instead.
  const pageRef = useRef<HTMLDivElement>(null);

  let body: ReactNode;
  if (query.isPending) {
    body = (
      <div role="status" aria-busy="true" aria-label="Loading members" className="flex flex-col gap-2">
        <Skeleton className="h-10" />
        <Skeleton className="h-10" />
        <Skeleton className="h-10" />
      </div>
    );
  } else if (query.isError) {
    body = <ErrorState error={failureFeedback(query.error)} onRetry={() => void query.refetch()} />;
  } else if (query.data.length === 0) {
    body = (
      <EmptyState
        icon={Users}
        title="No members yet"
        description="Members appear here once GitHub sync adds them to this organization."
      />
    );
  } else {
    const admins = query.data.filter((member) => member.role === "ADMIN").map((member) => member.login);
    body = (
      <div className="flex flex-col gap-4">
        {!canEditRoles && <NoAccessState action="change member roles" admins={admins} />}
        <MembersTable
          members={query.data}
          canEditRoles={canEditRoles}
          onRoleChange={(userId, role) => changeRole.mutate({ userId, role })}
          canRemove={canRemove}
          onRemove={(member) => setPending(member)}
        />
      </div>
    );
  }

  return (
    <div ref={pageRef} tabIndex={-1} className="flex flex-col gap-6 focus:outline-none">
      <PageHeader title="Members" description="People with access to this organization." />
      {body}
      {pending && (
        <ConfirmDialog
          open
          onOpenChange={(open) => {
            if (!open) setPending(null);
          }}
          title={`Remove ${pending.login}?`}
          description={RETURN_NOTE[pending.roleSource]}
          confirmLabel="Remove member"
          tone="danger"
          // The mutation reports its own outcome, so the dialog closes at once and a failure restores the row.
          onConfirm={async () => {
            removeMember.mutate({ userId: pending.userId, login: pending.login });
          }}
          returnFocusRef={pageRef}
        />
      )}
    </div>
  );
}
