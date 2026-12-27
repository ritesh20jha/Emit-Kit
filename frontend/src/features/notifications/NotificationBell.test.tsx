import { onlineManager, type QueryClient } from "@tanstack/react-query";
import { useLocation } from "@tanstack/react-router";
import { act, cleanup, screen, waitFor, within } from "@testing-library/react";
import { http, HttpResponse } from "msw";
import { afterEach, beforeEach, describe, expect, test, vi } from "vitest";
import { AppShell } from "@/features/shell";
import { qk } from "@/lib/api/queryKeys";
import { defaultMe } from "@/test/msw/handlers/me";
import { server } from "@/test/msw/server";
import { renderWithProviders } from "@/test/render";
import { stubViewport } from "@/test/renderRoute";
import { ThemeProvider } from "@/ui";
import type { components } from "@/lib/api/generated/schema";
import { NotificationBellSlot } from "./NotificationBellSlot";
import { NotificationBell } from "./NotificationBell";

type NotificationPage = components["schemas"]["NotificationPage"];
type NotificationItem = components["schemas"]["NotificationItem"];

const FEED_PATH = "/api/v1/me/notifications";
const STREAM_URL = "/api/v1/me/notifications/stream";

const latestItem: NotificationItem = {
  id: "n2",
  event: "RUN_FAILED",
  title: "Run failed",
  body: "billing-api 1.4.0",
  link: "/runs/01J",
  readAt: null,
  createdAt: "2026-12-26T09:00:00Z",
};

const emptyPage: NotificationPage = { items: [], nextCursor: null, unreadCount: 1 };

/** Stands in for the browser EventSource, as in lib/sse/useEventStream.test.ts. The test opens it, sends events and fails it. */
class FakeEventSource {
  static CONNECTING = 0;
  static OPEN = 1;
  static CLOSED = 2;
  static instances: FakeEventSource[] = [];

  readyState = FakeEventSource.CONNECTING;
  onopen: ((event: Event) => void) | null = null;
  onerror: ((event: Event) => void) | null = null;
  closed = false;
  private handlers = new Map<string, Array<(event: MessageEvent) => void>>();

  constructor(readonly url: string) {
    FakeEventSource.instances.push(this);
  }

  addEventListener(type: string, handler: (event: MessageEvent) => void) {
    this.handlers.set(type, [...(this.handlers.get(type) ?? []), handler]);
  }

  close() {
    this.closed = true;
    this.readyState = FakeEventSource.CLOSED;
  }

  open() {
    this.readyState = FakeEventSource.OPEN;
    this.onopen?.(new Event("open"));
  }

  send(type: string, data: string) {
    for (const handler of this.handlers.get(type) ?? []) handler(new MessageEvent(type, { data }));
  }

  fail(readyState: number) {
    this.readyState = readyState;
    this.onerror?.(new Event("error"));
  }
}

function latestSource(): FakeEventSource {
  const source = FakeEventSource.instances.at(-1);
  if (!source) throw new Error("no EventSource was created");
  return source;
}

/** One `feed` frame as the server sends it. */
const frame = (seq: number, unreadCount: number, latest: NotificationItem | null = null) =>
  JSON.stringify({ seq, unreadCount, latest });

/** Shows the current pathname so a test can see whether the shell moved. */
function Where() {
  return <output data-testid="where">{useLocation().pathname}</output>;
}

let consoleSpies: ReturnType<typeof vi.spyOn>[] = [];

beforeEach(() => {
  FakeEventSource.instances = [];
  vi.stubGlobal("EventSource", FakeEventSource);
  stubViewport(1280);
  consoleSpies = [vi.spyOn(console, "error"), vi.spyOn(console, "warn")];
  server.use(http.get(FEED_PATH, () => HttpResponse.json(emptyPage)));
});

afterEach(() => {
  // Unmount before reading the logs, so a late React or library warning is caught in the same test.
  cleanup();
  const logged = consoleSpies.flatMap((spy) => spy.mock.calls);
  for (const spy of consoleSpies) spy.mockRestore();
  vi.unstubAllGlobals();
  vi.doUnmock("./NotificationBell");
  vi.resetModules();
  onlineManager.setOnline(true);
  expect(logged).toEqual([]);
});

/** Renders the bell alone, with the feed page the test serves and the stub stream. */
function renderBell() {
  return renderWithProviders(
    <ThemeProvider>
      <NotificationBell />
      <Where />
    </ThemeProvider>,
    { route: "/" },
  );
}

/** Waits for the bell's stream, then opens it and delivers one frame. */
async function deliver(data: string) {
  await waitFor(() => expect(FakeEventSource.instances).toHaveLength(1));
  const source = latestSource();
  act(() => {
    source.open();
    source.send("feed", data);
  });
  return source;
}

describe("NotificationBell", () => {
  test("bell_showsUnreadBadgeFromSseFrame", async () => {
    renderBell();
    await waitFor(() => expect(FakeEventSource.instances).toHaveLength(1));
    expect(latestSource().url).toBe(STREAM_URL);

    await deliver(frame(1, 3));

    const bell = await screen.findByRole("button", { name: "Notifications, 3 unread" });
    expect(within(bell).getByText("3")).toBeInTheDocument();
  });

  test("bell_badgeAnchoredByItsLeftEdge", async () => {
    renderBell();
    await deliver(frame(1, 120));

    const bell = await screen.findByRole("button", { name: "Notifications, 120 unread" });
    // Anchored by the left edge, so "99+" grows to the right of the glyph instead of covering it.
    const badge = within(bell).getByText("99+");
    expect(badge).toHaveClass("left-3");
    expect(badge).toHaveClass("-top-3");
    expect(badge).not.toHaveClass("-right-1");
  });

  test("unmount_closesTheEventSource", async () => {
    const { unmount } = renderBell();
    await deliver(frame(1, 3));
    const source = latestSource();

    unmount();

    expect(source.closed).toBe(true);
  });

  test("bell_badgeHasOpaqueBackground", async () => {
    renderBell();
    await deliver(frame(1, 3));

    const bell = await screen.findByRole("button", { name: "Notifications, 3 unread" });
    // The accent variant's background is an 8% tint, which shows the bell icon through it. The badge must drop it.
    expect(within(bell).getByText("3")).toHaveClass("bg-surface");
    expect(within(bell).getByText("3")).not.toHaveClass("bg-accent/8");
  });

  test("bell_noFrameYet_usesPageCount", async () => {
    server.use(http.get(FEED_PATH, () => HttpResponse.json({ ...emptyPage, unreadCount: 4 })));
    renderBell();

    expect(await screen.findByRole("button", { name: "Notifications, 4 unread" })).toBeInTheDocument();
  });

  test("bell_zeroUnread_noBadge_nameIsNotifications", async () => {
    renderBell();
    await deliver(frame(1, 0));

    const bell = await screen.findByRole("button", { name: "Notifications" });
    expect(within(bell).queryByText(/^\d+\+?$/)).toBeNull();
    expect(screen.getByText("0 unread")).toBeInTheDocument();
  });

  test("bell_over99_showsNinetyNinePlus", async () => {
    renderBell();
    await deliver(frame(1, 120));

    const bell = await screen.findByRole("button", { name: "Notifications, 120 unread" });
    expect(within(bell).getByText("99+")).toBeInTheDocument();
    expect(within(bell).queryByText("120")).toBeNull();
  });

  test("bell_countRegionIsAriaLivePolite", async () => {
    renderBell();
    await deliver(frame(1, 3));

    const region = await screen.findByText("3 unread");
    expect(region).toHaveAttribute("aria-live", "polite");
    expect(region.closest("button")).toBeNull();
  });

  test("frameWithNewLatest_refetchesList", async () => {
    let reads = 0;
    server.use(
      http.get(FEED_PATH, () => {
        reads += 1;
        return HttpResponse.json(emptyPage);
      }),
    );
    renderBell();
    await waitFor(() => expect(reads).toBe(1));

    // No latest row yet, so nothing changed for the list.
    await deliver(frame(1, 1));
    await screen.findByRole("button", { name: "Notifications, 1 unread" });
    expect(reads).toBe(1);

    act(() => latestSource().send("feed", frame(2, 2, latestItem)));

    await waitFor(() => expect(reads).toBe(2));
  });

  test("firstFrameWithLatest_refetchesList", async () => {
    let reads = 0;
    server.use(
      http.get(FEED_PATH, () => {
        reads += 1;
        return HttpResponse.json(emptyPage);
      }),
    );
    renderBell();
    await waitFor(() => expect(reads).toBe(1));

    await deliver(frame(1, 1, latestItem));

    await waitFor(() => expect(reads).toBe(2));
  });

  test("frameWithSameLatest_doesNotRefetchList", async () => {
    let reads = 0;
    server.use(
      http.get(FEED_PATH, () => {
        reads += 1;
        return HttpResponse.json(emptyPage);
      }),
    );
    renderBell();
    await waitFor(() => expect(reads).toBe(1));
    await deliver(frame(1, 1, latestItem));
    await waitFor(() => expect(reads).toBe(2));

    // A mark-read frame keeps the same newest row, so the list is not read again.
    act(() => latestSource().send("feed", frame(2, 0, latestItem)));

    await screen.findByRole("button", { name: "Notifications" });
    expect(reads).toBe(2);
  });

  test("reconnecting_keepsLastCount_noErrorState", async () => {
    renderBell();
    const source = await deliver(frame(1, 3));
    await screen.findByRole("button", { name: "Notifications, 3 unread" });

    act(() => source.fail(FakeEventSource.CONNECTING));

    expect(screen.getByRole("button", { name: "Notifications, 3 unread" })).toBeInTheDocument();
    expect(screen.queryByRole("alert")).toBeNull();
  });
});

describe("NotificationBellSlot", () => {
  test("slot_flagOff_rendersNothing_opensNoEventSource", async () => {
    const { queryClient } = renderWithProviders(
      <ThemeProvider>
        <NotificationBellSlot orgId="org1" />
      </ThemeProvider>,
      { route: "/" },
    );
    await waitForFeatures(queryClient, "org1");

    expect(screen.queryByRole("button", { name: /Notifications/ })).toBeNull();
    expect(FakeEventSource.instances).toHaveLength(0);
  });

  test("slot_flagOnForOrg_rendersBell", async () => {
    server.use(http.get("/api/v1/me", () => HttpResponse.json({ ...defaultMe, features: ["IN_APP_FEED"] })));
    renderWithProviders(
      <ThemeProvider>
        <NotificationBellSlot orgId="org1" />
      </ThemeProvider>,
      { route: "/" },
    );

    expect(await screen.findByRole("button", { name: "Notifications" })).toBeInTheDocument();
    await waitFor(() => expect(FakeEventSource.instances).toHaveLength(1));
  });

  test("slot_readsTheFlagOfThePassedOrg", async () => {
    // The flag is on for org2 only, so the slot must read the org it is given.
    server.use(
      http.get("/api/v1/me", ({ request }) => {
        const orgId = new URL(request.url).searchParams.get("orgId");
        return HttpResponse.json({ ...defaultMe, features: orgId === "org2" ? ["IN_APP_FEED"] : [] });
      }),
    );
    const { queryClient } = renderWithProviders(
      <ThemeProvider>
        <NotificationBellSlot orgId="org1" />
      </ThemeProvider>,
      { route: "/" },
    );
    await waitForFeatures(queryClient, "org1");
    expect(screen.queryByRole("button", { name: /Notifications/ })).toBeNull();
    cleanup();

    renderWithProviders(
      <ThemeProvider>
        <NotificationBellSlot orgId="org2" />
      </ThemeProvider>,
      { route: "/" },
    );
    expect(await screen.findByRole("button", { name: "Notifications" })).toBeInTheDocument();
  });

  test("slot_chunkFailure_rendersNothing", async () => {
    vi.resetModules();
    vi.doMock("./NotificationBell", () => {
      throw new Error("Failed to fetch dynamically imported module");
    });
    const { NotificationBellSlot: FailingSlot } = await import("./NotificationBellSlot");
    server.use(http.get("/api/v1/me", () => HttpResponse.json({ ...defaultMe, features: ["IN_APP_FEED"] })));
    const { queryClient } = renderWithProviders(
      <ThemeProvider>
        <FailingSlot orgId="org1" />
        <span>top bar still here</span>
      </ThemeProvider>,
      { route: "/" },
    );
    await waitForFeatures(queryClient, "org1");

    // The bell's import is the one that fails. Wait until it has settled, then check that the sibling is still there.
    await act(() => vi.dynamicImportSettled());
    expect(screen.getByText("top bar still here")).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /Notifications/ })).toBeNull();
    expect(FakeEventSource.instances).toHaveLength(0);
  });
});

describe("top bar mount", () => {
  test("topBar_mountsBellInActionsSlot", async () => {
    server.use(http.get("/api/v1/me", () => HttpResponse.json({ ...defaultMe, features: ["IN_APP_FEED"] })));
    renderWithProviders(
      <ThemeProvider>
        <AppShell>
          <p>page body</p>
        </AppShell>
      </ThemeProvider>,
      { route: "/orgs/org1" },
    );

    const bell = await screen.findByRole("button", { name: "Notifications" });
    const slot = document.querySelector<HTMLElement>('[data-slot="top-bar-actions"]');
    expect(slot).toContainElement(bell);
  });

  test("topBar_flagOff_slotIsEmptyAndHidden", async () => {
    renderWithProviders(
      <ThemeProvider>
        <AppShell>
          <p>page body</p>
        </AppShell>
      </ThemeProvider>,
      { route: "/orgs/org1" },
    );

    await screen.findByText("page body");
    const slot = document.querySelector<HTMLElement>('[data-slot="top-bar-actions"]');
    expect(slot).not.toBeNull();
    expect(slot?.childNodes).toHaveLength(0);
    expect(slot).toHaveClass("empty:hidden");
    expect(FakeEventSource.instances).toHaveLength(0);
  });
});

/** Waits until the org's flag list has loaded, so a "nothing rendered" assertion is not made before the answer. */
async function waitForFeatures(queryClient: QueryClient, orgId: string) {
  await waitFor(() => expect(queryClient.getQueryState(qk.features(orgId))?.status).toBe("success"));
}
