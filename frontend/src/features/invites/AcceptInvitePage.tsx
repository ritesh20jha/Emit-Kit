import { useQuery } from "@tanstack/react-query";
import { Link } from "@tanstack/react-router";
import { LogIn } from "lucide-react";
import { type ReactNode, useEffect, useRef } from "react";
import { Brand } from "@/features/shell";
import { AppError, failureFeedback } from "@/lib/api/appError";
import { meQuery } from "@/lib/auth/session";
import { cn } from "@/lib/utils/cn";
import { Button, buttonClasses, ErrorState, Skeleton } from "@/ui";
import { useAcceptInvite } from "./api";

export interface AcceptInvitePageProps {
  token: string;
}

const NOTICE = "rounded-control border border-status-failed/35 bg-status-failed/8 px-3 py-2 text-sm text-status-failed";
/** Informational, not a failure: neutral tokens. */
const INFO = "rounded-control border border-border bg-bg-subtle px-3 py-2 text-sm text-fg";
const LINK = "rounded-control text-fg underline-offset-4 hover:underline";

/**
 * The page behind an invite link. It is public, so a signed-out visitor sees the invite and a way to sign in. It has no
 * org context, so it checks no feature flag: accept answers 404 for a flag-off org, which shows the invalid-link state.
 */
export function AcceptInvitePage({ token }: AcceptInvitePageProps) {
  // This page only: an errored /me that refetches (on focus or reconnect) goes back to pending, so a signed-out visitor
  // returning to the tab would see the card flash to a skeleton. meQuery itself is unchanged.
  const me = useQuery({ ...meQuery, refetchOnWindowFocus: false, refetchOnReconnect: false });
  const accept = useAcceptInvite(token);
  // Set on the first press. A second press before the button re-renders as busy must not post again.
  const pressed = useRef(false);

  if (me.isPending) {
    return (
      <Frame title="Organization invite">
        <div role="status" aria-busy="true" className="flex flex-col gap-3">
          <span className="sr-only">Loading invite…</span>
          <Skeleton className="h-4 w-3/4" />
          <Skeleton className="h-10 w-40" />
        </div>
      </Frame>
    );
  }
  // A 401 from /me, or from accept when the session ended on this page, means signed out. It is not an error here.
  if (statusOf(me.error) === 401 || statusOf(accept.error) === 401) {
    // Focus moves to the heading only when an accept attempt ended the session; a first load keeps focus where it is.
    return <SignedOut token={token} focusTitle={statusOf(accept.error) === 401} />;
  }
  // A failed /me refetch after a successful accept keeps the page as it is; only a first failure replaces it.
  if (me.isError && me.data === undefined) {
    return (
      <Frame title="Organization invite">
        <ErrorState error={failureFeedback(me.error)} onRetry={() => void me.refetch()} />
      </Frame>
    );
  }

  const outcome = statusOf(accept.error);
  if (outcome === 410) {
    return (
      <Frame title="Invite unavailable" focusTitle>
        <p role="alert" className={NOTICE}>This invite has expired or was already used.</p>
        <Link to="/" className={cn(LINK, "self-start")}>Go to EmitKit</Link>
      </Frame>
    );
  }
  if (outcome === 409) {
    const orgId = accept.error instanceof AppError ? accept.error.extra.orgId : undefined;
    return (
      <Frame title="Already a member" focusTitle>
        <p role="status" className={INFO}>You are already a member of this organization.</p>
        {typeof orgId === "string" ? (
          <Link to="/orgs/$orgId" params={{ orgId }} className={cn(LINK, "self-start")}>Go to the organization</Link>
        ) : (
          <Link to="/" className={cn(LINK, "self-start")}>Go to EmitKit</Link>
        )}
      </Frame>
    );
  }
  if (outcome === 404) {
    return (
      <Frame title="Invite not valid" focusTitle>
        <p role="alert" className={NOTICE}>This invite link is not valid.</p>
      </Frame>
    );
  }

  const busy = accept.isPending || accept.isSuccess;
  // The account that joins is the signed-in one. The generic line covers a session that has no login to show.
  const login = me.data?.login;
  return (
    <Frame title="Join the organization">
      <p className="text-sm text-fg-muted">
        {login
          ? `Accepting adds @${login} to the organization, with the role the invite gives you.`
          : "Accepting adds your GitHub account to the organization, with the role the invite gives you."}
      </p>
      {accept.isError && <p role="alert" className={NOTICE}>{failureFeedback(accept.error).message}</p>}
      <Button
        className="self-start"
        // loading keeps the button focusable and sets aria-disabled; its own click guard stops a second press.
        loading={busy}
        onClick={() => {
          if (pressed.current) return;
          pressed.current = true;
          // A failed accept is retryable, so the next press posts again.
          accept.mutate(undefined, {
            onError: () => {
              pressed.current = false;
            },
          });
        }}
      >
        Accept invite
      </Button>
    </Frame>
  );
}

function SignedOut({ token, focusTitle = false }: { token: string; focusTitle?: boolean }) {
  return (
    <Frame title="You're invited to join an organization" focusTitle={focusTitle}>
      <p className="text-sm text-fg-muted">
        Sign in with the GitHub account you want to join with. Accepting the invite adds that account to the organization.
      </p>
      <a
        href={`/oauth2/authorization/github?next=${encodeURIComponent(`/invite/${token}`)}`}
        className={cn(buttonClasses("primary", "md"), "self-start")}
      >
        <LogIn aria-hidden="true" className="size-4" />
        Sign in with GitHub
      </a>
    </Frame>
  );
}

/** The status code of a failed request, or undefined for anything else. */
function statusOf(error: unknown): number | undefined {
  return error instanceof AppError ? error.status : undefined;
}

/**
 * The public page's frame: the wordmark, then one card with the page's only h1. An outcome that follows an accept
 * attempt passes focusTitle, so keyboard focus moves to the new heading instead of falling to the body.
 */
function Frame({ title, focusTitle = false, children }: { title: string; focusTitle?: boolean; children: ReactNode }) {
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => {
    if (focusTitle) heading.current?.focus();
  }, [focusTitle]);
  return (
    <main className="flex min-h-dvh flex-col items-center justify-center gap-8 px-6 py-12">
      <Brand />
      <section className="flex w-full max-w-md flex-col gap-4 rounded-card border border-border bg-surface p-6 shadow-raised">
        <h1 ref={heading} tabIndex={-1} className="text-xl font-semibold tracking-tight text-fg focus:outline-none">
          {title}
        </h1>
        {children}
      </section>
    </main>
  );
}
