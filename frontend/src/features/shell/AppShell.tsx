import { useRouter, useRouterState } from "@tanstack/react-router";
import { type ReactNode, useEffect, useState } from "react";
import { NotificationBellSlot } from "@/features/notifications";
import { AppError } from "@/lib/api/appError";
import { useMe } from "@/lib/auth/session";
import {
  CommandPalette,
  CommandRegistryProvider,
  type FeedbackError,
  ErrorState,
  ShortcutsHelp,
  ShortcutsProvider,
  Skeleton,
  useMediaQuery,
} from "@/ui";
import { AppCommands } from "./AppCommands";
import { defaultOrgId, lastOrg } from "./lastOrg";
import { MobileDrawer } from "./MobileDrawer";
import { Sidebar } from "./Sidebar";
import { TopBar } from "./TopBar";

const MOBILE_QUERY = "(max-width: 767px)";

/** The orgId of the deepest matched route that has one, so org pages can name their org in the URL. */
function useRouteOrgId(): string | undefined {
  return useRouterState({
    select: (state) => {
      for (const match of [...state.matches].reverse()) {
        const orgId = (match.params as { orgId?: unknown }).orgId;
        if (typeof orgId === "string") return orgId;
      }
      return undefined;
    },
  });
}

/** Chrome for signed-in pages: org navigation beside the content, or a drawer below 768 px. */
export function AppShell({ children }: { children: ReactNode }) {
  const { data: me } = useMe();
  const routeOrgId = useRouteOrgId();
  const isMobile = useMediaQuery(MOBILE_QUERY);
  const [paletteOpen, setPaletteOpen] = useState(false);
  const orgs = me?.orgs;

  // Visiting an org page makes it the one that `/` opens next time.
  useEffect(() => {
    if (routeOrgId !== undefined && orgs?.some((org) => org.orgId === routeOrgId)) lastOrg.set(routeOrgId);
  }, [routeOrgId, orgs]);

  if (!me) return <ShellSkeleton />;
  const nav = { orgs: me.orgs, currentOrgId: routeOrgId ?? defaultOrgId(me.orgs, lastOrg.get()) };
  // The palette and shortcuts mount here, so every signed-in page gets them and the skeleton does not.
  return (
    <CommandRegistryProvider>
      <ShortcutsProvider>
        <AppCommands orgs={me.orgs} currentOrgId={nav.currentOrgId} />
        <CommandPalette open={paletteOpen} onOpenChange={setPaletteOpen} />
        <ShortcutsHelp />
        <div className="flex min-h-dvh">
          {!isMobile && (
            <aside className="sticky top-0 h-dvh w-60 shrink-0 overflow-y-auto border-r border-border bg-surface">
              <Sidebar {...nav} />
            </aside>
          )}
          <div className="flex min-w-0 flex-1 flex-col">
            <TopBar
              user={me}
              menu={isMobile ? <MobileDrawer {...nav} /> : undefined}
              onSearch={() => setPaletteOpen(true)}
              actions={<NotificationBellSlot orgId={nav.currentOrgId} />}
            />
            <main className="mx-auto w-full max-w-content flex-1 px-4 py-6 md:px-8 md:py-8">{children}</main>
          </div>
        </div>
      </ShortcutsProvider>
    </CommandRegistryProvider>
  );
}

/** Loading state of the shell: a skeleton in the shape of the chrome, so the page does not jump when it arrives. */
export function ShellSkeleton() {
  return (
    <div aria-busy="true" className="flex min-h-dvh">
      <p role="status" className="sr-only">Loading EmitKit</p>
      <div className="flex w-60 shrink-0 flex-col gap-3 border-r border-border bg-surface p-3">
        <Skeleton className="h-8" />
        <Skeleton className="h-8" />
        <Skeleton className="h-8" />
      </div>
      <div className="flex flex-1 flex-col gap-4 p-4">
        <Skeleton className="h-10" />
        <Skeleton className="h-6 w-48" />
      </div>
    </div>
  );
}

/** The shell could not load the session. Retry runs the route's loaders again. */
export function ShellError({ error }: { error: unknown }) {
  const router = useRouter();
  // Only an API error keeps its own message and code; anything else (a network failure) gets a plain one.
  const feedback: FeedbackError = error instanceof AppError ? error : { message: "EmitKit could not load this page." };
  return (
    <div className="flex min-h-dvh items-center justify-center p-4">
      <div className="w-full max-w-md">
        <ErrorState error={feedback} onRetry={() => void router.invalidate()} />
      </div>
    </div>
  );
}
