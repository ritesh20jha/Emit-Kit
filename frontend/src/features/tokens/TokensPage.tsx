import { type UseQueryResult, useQuery } from "@tanstack/react-query";
import { KeyRound } from "lucide-react";
import { type ReactNode, type RefObject, useRef, useState } from "react";
import { membersQuery } from "@/features/members";
import { AppError, failureFeedback } from "@/lib/api/appError";
import { usePermission } from "@/lib/auth/permissions";
import { type FeatureFlag, featuresQueryOptions, useFeatureStatus } from "@/lib/features";
import { Button, ConfirmDialog, CopyOnceDialog, EmptyState, ErrorState, NoAccessState, Skeleton } from "@/ui";
import { type Token, tokenPrefixLabel, tokensQuery, useHiddenRevokeIds, useRevokeToken } from "./api";
import { CreateTokenDialog } from "./CreateTokenDialog";
import { TokensTable } from "./TokensTable";

export interface TokensPageProps {
  orgId: string;
}

/** The org's API tokens, for admins. Gates run in order: the flag, then the permission, then the data. */
export function TokensPage({ orgId }: TokensPageProps) {
  const flag = useFeatureStatus("API_TOKENS", orgId);
  // Read here rather than in a child: a child that mounts after a failure would refetch the failed flag request again.
  const flags = useQuery(featuresQueryOptions(orgId));
  const canManage = usePermission("MEMBER_ROLE_EDIT", orgId);
  const headingRef = useRef<HTMLHeadingElement>(null);
  // The new token lives in this state only while its copy dialog is open. It is never cached or stored.
  const [created, setCreated] = useState<string | null>(null);
  let content: ReactNode;
  if (flag === "pending") content = <LoadingRows />;
  else if (flag === "off") content = <FlagOff flags={flags} />;
  else content = <TokensSection orgId={orgId} canManage={canManage} headingRef={headingRef} onCreated={setCreated} />;
  return (
    <>
      {content}
      <CopyOnceDialog
        open={created !== null}
        value={created ?? ""}
        title="Token created"
        description="Copy it now and store it somewhere safe. It is shown only once."
        onClose={() => setCreated(null)}
        returnFocusRef={headingRef}
      />
    </>
  );
}

interface TokensSectionProps {
  orgId: string;
  canManage: boolean;
  headingRef: RefObject<HTMLHeadingElement | null>;
  onCreated: (token: string) => void;
}

function TokensSection({ orgId, canManage, headingRef, onCreated }: TokensSectionProps) {
  // Only one of these runs. Admins list the tokens; everyone else gets the admins line from the members list.
  const tokens = useQuery({ ...tokensQuery(orgId), enabled: canManage });
  const members = useQuery({ ...membersQuery(orgId), enabled: !canManage });
  const [creating, setCreating] = useState(false);
  // One ref for both create buttons. Only one of them is mounted at a time.
  const openerRef = useRef<HTMLButtonElement>(null);
  const createButton = <Button ref={openerRef} onClick={() => setCreating(true)}>Create token</Button>;
  const revoke = useRevokeToken(orgId);
  /** The token whose revoke is being confirmed, or null. */
  const [revoking, setRevoking] = useState<Token | null>(null);
  // Where focus goes when the revoke dialog closes: the opener on cancel, the heading after a confirm.
  const returnFocus = useRef<HTMLElement | null>(null);

  function openRevoke(token: Token, opener: HTMLButtonElement) {
    returnFocus.current = opener;
    setRevoking(token);
  }

  /**
   * Closes the dialog at once and starts the revoke; the row goes before the server answers. The row may be gone when
   * the dialog closes, so focus goes to the heading, which is always there.
   */
  async function confirmRevoke(token: Token) {
    returnFocus.current = headingRef.current;
    setRevoking(null);
    revoke.mutate(token);
  }

  // A row being revoked, or already revoked, stays hidden even when a late read still lists it.
  const hidden = useHiddenRevokeIds(orgId);
  const rows = tokens.data?.filter((token) => !hidden.includes(token.id));
  // A 403 means the user may not manage this org's tokens, which is a permission state. It wins over cached rows.
  const forbidden = isForbidden(tokens.error);
  let body: ReactNode;
  if (!canManage) {
    const admins = members.data?.filter((member) => member.role === "ADMIN").map((member) => member.login);
    body = <NoAccessState action="manage API tokens" admins={admins} />;
  } else if (forbidden) {
    body = <NoAccessState action="manage API tokens" />;
  } else if (rows === undefined) {
    body = tokens.isError ? (
      <ErrorState error={failureFeedback(tokens.error)} onRetry={() => void tokens.refetch()} />
    ) : (
      <LoadingRows />
    );
  } else if (rows.length === 0) {
    body = (
      <EmptyState
        icon={KeyRound}
        title="No API tokens yet"
        description="Create a token so scripts and CI can trigger runs and read specs."
        action={createButton}
      />
    );
  } else {
    body = <TokensTable tokens={rows} onRevoke={openRevoke} />;
  }

  return (
    <section className="flex flex-col gap-6">
      <header className="flex flex-wrap items-end justify-between gap-4">
        <div className="flex min-w-0 flex-col gap-1">
          <h2 ref={headingRef} tabIndex={-1} className="text-lg font-semibold tracking-tight text-fg">
            API tokens
          </h2>
          <p className="max-w-prose text-sm text-fg-muted">Tokens let scripts and CI call the API for this organization.</p>
        </div>
        {canManage && !forbidden && rows !== undefined && rows.length > 0 && createButton}
      </header>
      {body}
      {canManage && (
        <CreateTokenDialog
          open={creating}
          onOpenChange={setCreating}
          orgId={orgId}
          returnFocusRef={openerRef}
          onCreated={onCreated}
        />
      )}
      {canManage && revoking && (
        <ConfirmDialog
          open
          onOpenChange={(open) => {
            if (!open) setRevoking(null);
          }}
          title={<span className="wrap-anywhere">{`Revoke ${revoking.name}?`}</span>}
          description={
            <>
              Token <code className="font-mono text-xs">{tokenPrefixLabel(revoking.prefix)}</code>. Anything that uses
              this token stops working immediately. This cannot be undone.
            </>
          }
          confirmLabel="Revoke token"
          tone="danger"
          onConfirm={() => confirmRevoke(revoking)}
          returnFocusRef={returnFocus}
        />
      )}
    </section>
  );
}

/** The flag is off, or its request failed with nothing cached. A failed request can be retried; a flag that is off cannot. */
function FlagOff({ flags }: { flags: UseQueryResult<FeatureFlag[], Error> }) {
  if (flags.isError && flags.data === undefined) {
    return <ErrorState error={failureFeedback(flags.error)} onRetry={() => void flags.refetch()} />;
  }
  return <EmptyState icon={KeyRound} title="API tokens are not available for this organization." />;
}

function isForbidden(error: unknown): boolean {
  return error instanceof AppError && error.status === 403;
}

function LoadingRows() {
  return (
    <div aria-busy="true" className="flex flex-col gap-2">
      <span className="sr-only">Loading API tokens…</span>
      {[0, 1, 2].map((index) => (
        <Skeleton key={index} className="h-12" />
      ))}
    </div>
  );
}
