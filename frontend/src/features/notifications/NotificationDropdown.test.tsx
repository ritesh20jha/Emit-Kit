import { onlineManager, QueryClient, QueryClientProvider, useQuery } from "@tanstack/react-query";
import { act, cleanup, render, renderHook, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { useLocation } from "@tanstack/react-router";
import { http, HttpResponse } from "msw";
import type { ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, test, vi } from "vitest";
import type { components } from "@/lib/api/generated/schema";
import { qk } from "@/lib/api/queryKeys";
import { relativeTime } from "@/lib/utils/dates";
import { server } from "@/test/msw/server";
import { renderWithProviders } from "@/test/render";
import { DropdownMenu, Toaster, ThemeProvider, toast } from "@/ui";
import { notificationsQuery, useMarkRead } from "./api";
import { NotificationDropdown } from "./NotificationDropdown";

type NotificationItem = components["schemas"]["NotificationItem"];
type NotificationPage = components["schemas"]["NotificationPage"];

const FEED_PATH = "/api/v1/me/notifications";
const READ_PATH = "/api/v1/me/notifications/read";

const item = {
  id: "n1",
  event: "RUN_FAILED",
  title: "Run failed",
  body: "billing-api 1.4.0",
  link: "/runs/01J",
  readAt: null,
  createdAt: "2026-12-26T09:00:00Z",
} as const;

const page: NotificationPage = { items: [item], nextCursor: null, unreadCount: 1 };

/** A problem body, as the API answers a failed request. */
function problem(status: number, code: string, detail: string) {
  return HttpResponse.json({ type: "about:blank", title: "Error", status, code, detail }, { status });
}

let consoleSpies: ReturnType<typeof vi.spyOn>[] = [];

beforeEach(() => {
  consoleSpies = [vi.spyOn(console, "error"), vi.spyOn(console, "warn")];
  // Every test renders the query, so every test serves the first page unless it overrides this.
  server.use(http.get(FEED_PATH, () => HttpResponse.json(page)));
});

afterEach(() => {
  // Unmount first: a mounted query would refetch when the network comes back online below, and that request would
  // land in the next test. Then read the logged calls and restore the spies. Then reset the shared state, so a failing
  // assertion cannot leak into later tests. A test must not leave React or library warnings behind.
  cleanup();
  const logged = consoleSpies.flatMap((spy) => spy.mock.calls);
  for (const spy of consoleSpies) spy.mockRestore();
  onlineManager.setOnline(true);
  toast.dismiss();
  expect(logged).toEqual([]);
});

type Settled = "resolved" | "rejected" | "pending";

/**
 * Starts the call and reports how its promise settled, or "pending" if it has not settled within a short wait. The
 * wait runs inside act, so the hook's state updates are not reported as warnings.
 */
async function settleInAct(start: () => Promise<unknown>, ms = 500): Promise<Settled> {
  let outcome: Settled = "pending";
  await act(async () => {
    const settled = start().then(
      () => "resolved" as const,
      () => "rejected" as const,
    );
    const timeout = new Promise<Settled>((resolve) => setTimeout(() => resolve("pending"), ms));
    outcome = await Promise.race([settled, timeout]);
  });
  return outcome;
}

/**
 * Renders the feed query and the mark-read mutation. The toaster has its own root, so a test that unmounts the hook
 * still shows what the mutation toasted.
 */
function renderFeed() {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: Infinity } } });
  render(
    <ThemeProvider>
      <Toaster />
    </ThemeProvider>,
  );
  const wrapper = ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
  );
  const hook = renderHook(() => ({ feed: useQuery(notificationsQuery()), markRead: useMarkRead() }), { wrapper });
  return hook;
}

describe("notifications feed api", () => {
  test("feedQuery_requestsLimit10", async () => {
    let requested: URL | undefined;
    server.use(
      http.get(FEED_PATH, ({ request }) => {
        requested = new URL(request.url);
        return HttpResponse.json(page);
      }),
    );
    const { result } = renderFeed();

    await waitFor(() => expect(result.current.feed.isSuccess).toBe(true));
    expect(requested?.searchParams.get("limit")).toBe("10");
    expect(result.current.feed.data).toEqual(page);
  });

  test("markRead_postsIdsForOneItem", async () => {
    let body: unknown;
    server.use(
      http.post(READ_PATH, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ unreadCount: 0 });
      }),
    );
    const { result } = renderFeed();
    await waitFor(() => expect(result.current.feed.isSuccess).toBe(true));

    act(() => result.current.markRead.mutate({ ids: ["n1"] }));

    await waitFor(() => expect(result.current.markRead.isSuccess).toBe(true));
    expect(body).toEqual({ ids: ["n1"] });
    expect(result.current.markRead.data).toEqual({ unreadCount: 0 });
  });

  test("markAll_postsAllTrue", async () => {
    let body: unknown;
    server.use(
      http.post(READ_PATH, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ unreadCount: 0 });
      }),
    );
    const { result } = renderFeed();
    await waitFor(() => expect(result.current.feed.isSuccess).toBe(true));

    act(() => result.current.markRead.mutate({ all: true }));

    await waitFor(() => expect(result.current.markRead.isSuccess).toBe(true));
    expect(body).toEqual({ all: true });
  });

  test("markRead_failedPostShowsTheServerDetail", async () => {
    server.use(
      http.post(READ_PATH, () => problem(500, "INTERNAL", "Could not mark notifications as read")),
    );
    const { result } = renderFeed();
    await waitFor(() => expect(result.current.feed.isSuccess).toBe(true));

    act(() => result.current.markRead.mutate({ all: true }));

    expect(await screen.findByText("Could not mark notifications as read")).toBeInTheDocument();
    expect(result.current.markRead.isError).toBe(true);
  });

  test("markRead_refetchesTheFeedOnSettle", async () => {
    let feedReads = 0;
    server.use(
      http.get(FEED_PATH, () => {
        feedReads += 1;
        return HttpResponse.json(page);
      }),
      http.post(READ_PATH, () => HttpResponse.json({ unreadCount: 0 })),
    );
    const { result } = renderFeed();
    await waitFor(() => expect(feedReads).toBe(1));

    act(() => result.current.markRead.mutate({ ids: ["n1"] }));

    await waitFor(() => expect(result.current.markRead.isSuccess).toBe(true));
    await waitFor(() => expect(feedReads).toBe(2));
  });

  test("markRead_refetchesTheFeedWhenThePostFails", async () => {
    let feedReads = 0;
    server.use(
      http.get(FEED_PATH, () => {
        feedReads += 1;
        return HttpResponse.json(page);
      }),
      http.post(READ_PATH, () => problem(500, "INTERNAL", "Could not mark notifications as read")),
    );
    const { result } = renderFeed();
    await waitFor(() => expect(feedReads).toBe(1));

    act(() => result.current.markRead.mutate({ ids: ["n1"] }));

    await waitFor(() => expect(result.current.markRead.isError).toBe(true));
    await waitFor(() => expect(feedReads).toBe(2));
  });

  test("markRead_errorToastStillShowsAfterTheCallerUnmounts", async () => {
    let release: () => void = () => {};
    const gate = new Promise<void>((resolve) => {
      release = resolve;
    });
    server.use(
      http.post(READ_PATH, async () => {
        await gate;
        return problem(500, "INTERNAL", "Could not mark notifications as read");
      }),
    );
    const { result, unmount } = renderFeed();
    await waitFor(() => expect(result.current.feed.isSuccess).toBe(true));

    act(() => result.current.markRead.mutate({ all: true }));
    unmount();
    release();

    expect(await screen.findByText("Could not mark notifications as read")).toBeInTheDocument();
  });

  test("markRead_offlineClickSendsAndFailsWithAToast", async () => {
    let posts = 0;
    server.use(
      http.post(READ_PATH, () => {
        posts += 1;
        return HttpResponse.error();
      }),
    );
    const { result } = renderFeed();
    await waitFor(() => expect(result.current.feed.isSuccess).toBe(true));

    onlineManager.setOnline(false);
    act(() => result.current.markRead.mutate({ ids: ["n1"] }));

    // networkMode "always": the request goes out and fails, rather than pausing until the browser is back online.
    expect(await screen.findByText("Something went wrong. Try again.")).toBeInTheDocument();
    expect(posts).toBe(1);
  });

  test("markRead_mutateAsyncResolvesWhileTheFeedRefetchIsStillOpen", async () => {
    let reads = 0;
    let release: () => void = () => {};
    const gate = new Promise<void>((resolve) => {
      release = resolve;
    });
    server.use(
      http.get(FEED_PATH, async () => {
        reads += 1;
        // The first read is the page; the refetch after the POST is held open until the test releases it.
        if (reads > 1) await gate;
        return HttpResponse.json(page);
      }),
      http.post(READ_PATH, () => HttpResponse.json({ unreadCount: 0 })),
    );
    const { result } = renderFeed();
    await waitFor(() => expect(result.current.feed.isSuccess).toBe(true));

    try {
      // The caller navigates after mutateAsync, so it must not wait for the refetch to finish.
      expect(await settleInAct(() => result.current.markRead.mutateAsync({ ids: ["n1"] }))).toBe("resolved");
      await waitFor(() => expect(reads).toBe(2));
    } finally {
      release();
    }
  });

  test("markRead_mutateAsyncRejectsWhileTheFeedRefetchIsStillOpen", async () => {
    let reads = 0;
    let release: () => void = () => {};
    const gate = new Promise<void>((resolve) => {
      release = resolve;
    });
    server.use(
      http.get(FEED_PATH, async () => {
        reads += 1;
        if (reads > 1) await gate;
        return HttpResponse.json(page);
      }),
      http.post(READ_PATH, () => problem(500, "INTERNAL", "Could not mark notifications as read")),
    );
    const { result } = renderFeed();
    await waitFor(() => expect(result.current.feed.isSuccess).toBe(true));

    try {
      expect(await settleInAct(() => result.current.markRead.mutateAsync({ ids: ["n1"] }))).toBe("rejected");
      await waitFor(() => expect(reads).toBe(2));
    } finally {
      release();
    }
    expect(await screen.findByText("Could not mark notifications as read")).toBeInTheDocument();
  });
});

/** Shows the current pathname, so a test can see whether a row click navigated. */
function Where() {
  return <output data-testid="where">{useLocation().pathname}</output>;
}

/** A row with a link the tests can check, and a createdAt two hours back. */
const row = (id: string, overrides: Partial<NotificationItem> = {}): NotificationItem => ({
  ...item,
  id,
  link: `/runs/${id}`,
  createdAt: new Date(Date.now() - 2 * 3_600_000).toISOString(),
  ...overrides,
});

/** Subscribes to the feed while the menu is closed, as the bell does, so the first page is loaded before the menu opens. */
function FeedSubscriber() {
  useQuery(notificationsQuery());
  return null;
}

/** Renders the dropdown in a menu opened from a plain trigger, with a router so row clicks can navigate. */
function renderMenu(unreadCount = 1) {
  return renderWithProviders(
    <ThemeProvider>
      <Toaster />
      <FeedSubscriber />
      <DropdownMenu trigger={<button type="button">Open notifications</button>}>
        <NotificationDropdown unreadCount={unreadCount} />
      </DropdownMenu>
      <Where />
    </ThemeProvider>,
    { route: "/" },
  );
}

const OPENER = { name: "Open notifications" };

async function openWithMouse(user: ReturnType<typeof userEvent.setup>) {
  await user.click(await screen.findByRole("button", OPENER));
}

/**
 * Opens the menu from the keyboard once the feed has settled. Radix focuses the first item at open, so the rows must
 * already be there, as they are in the app where the bell has loaded the feed.
 */
async function openWithKeyboard(user: ReturnType<typeof userEvent.setup>, queryClient: QueryClient) {
  await waitFor(() => expect(queryClient.getQueryState(qk.feed)?.status).not.toBe("pending"));
  (await screen.findByRole("button", OPENER)).focus();
  await user.keyboard("{Enter}");
}

function whereAmI() {
  return screen.getByTestId("where").textContent;
}

describe("NotificationDropdown", () => {
  test("loading_showsSkeletonRows", async () => {
    const user = userEvent.setup();
    let release: () => void = () => {};
    const gate = new Promise<void>((resolve) => {
      release = resolve;
    });
    server.use(
      http.get(FEED_PATH, async () => {
        await gate;
        return HttpResponse.json(page);
      }),
    );
    renderMenu();
    await openWithMouse(user);

    const status = await screen.findByRole("status");
    expect(status).toHaveTextContent("Loading notifications");
    expect(status.querySelectorAll('[class*="animate-pulse"]')).toHaveLength(3);

    release();
    expect(await screen.findByRole("menuitem", { name: /Run failed/ })).toBeInTheDocument();
  });

  test("empty_showsNoNotificationsYet", async () => {
    const user = userEvent.setup();
    server.use(http.get(FEED_PATH, () => HttpResponse.json({ items: [], nextCursor: null, unreadCount: 0 })));
    renderMenu(0);
    await openWithMouse(user);

    expect(await screen.findByText("No notifications yet")).toBeInTheDocument();
  });

  test("error_showsErrorStateWithRetry", async () => {
    const user = userEvent.setup();
    let failing = true;
    server.use(
      http.get(FEED_PATH, () =>
        failing ? problem(500, "INTERNAL", "Notifications are unavailable") : HttpResponse.json(page),
      ),
    );
    renderMenu();
    await openWithMouse(user);

    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent("Notifications are unavailable");
    // ErrorState has no button inside the menu: the retry is a menu item, reachable from the keyboard.
    expect(within(alert).queryByRole("button")).toBeNull();

    failing = false;
    await user.click(screen.getByRole("menuitem", { name: "Retry" }));

    expect(await screen.findByRole("menuitem", { name: /Run failed/ })).toBeInTheDocument();
    expect(screen.getByRole("menu")).toBeInTheDocument();
  });

  test("rows_showTitleBodyRelativeTimeAndUnreadDot", async () => {
    const user = userEvent.setup();
    const unread = row("n1");
    const read = row("n2", { title: "Invite accepted", body: "", readAt: "2026-12-26T10:00:00Z" });
    server.use(http.get(FEED_PATH, () => HttpResponse.json({ items: [unread, read], nextCursor: null, unreadCount: 1 })));
    renderMenu();
    await openWithMouse(user);

    const unreadRow = await screen.findByRole("menuitem", { name: /Run failed/ });
    // Title and body are clamped by line-clamp-2, which only works while they are not forced to display: block.
    expect(within(unreadRow).getByText("Run failed")).toHaveClass("line-clamp-2");
    expect(within(unreadRow).getByText("Run failed")).not.toHaveClass("block");
    expect(within(unreadRow).getByText("billing-api 1.4.0")).toHaveClass("line-clamp-2");
    expect(within(unreadRow).getByText("billing-api 1.4.0")).not.toHaveClass("block");
    expect(within(unreadRow).getByText("billing-api 1.4.0")).toBeInTheDocument();
    expect(unreadRow).toHaveTextContent(relativeTime(unread.createdAt));
    expect(within(unreadRow).getByText("Unread")).toBeInTheDocument();

    const readRow = screen.getByRole("menuitem", { name: /Invite accepted/ });
    expect(readRow).toHaveTextContent(relativeTime(read.createdAt));
    expect(within(readRow).queryByText("Unread")).toBeNull();
  });

  test("clickItem_marksReadThenNavigatesToLink", async () => {
    const user = userEvent.setup();
    let body: unknown;
    server.use(
      http.get(FEED_PATH, () => HttpResponse.json({ items: [row("n1", { link: "/runs/r1" })], nextCursor: null, unreadCount: 1 })),
      http.post(READ_PATH, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ unreadCount: 0 });
      }),
    );
    renderMenu();
    await openWithMouse(user);

    await user.click(await screen.findByRole("menuitem", { name: /Run failed/ }));

    await waitFor(() => expect(whereAmI()).toBe("/runs/r1"));
    expect(body).toEqual({ ids: ["n1"] });
  });

  test("clickItem_doesNotNavigateWhilePostIsPending", async () => {
    const user = userEvent.setup();
    let posted = false;
    let release: () => void = () => {};
    const gate = new Promise<void>((resolve) => {
      release = resolve;
    });
    server.use(
      http.get(FEED_PATH, () => HttpResponse.json({ items: [row("n1", { link: "/runs/r1" })], nextCursor: null, unreadCount: 1 })),
      http.post(READ_PATH, async () => {
        posted = true;
        await gate;
        return HttpResponse.json({ unreadCount: 0 });
      }),
    );
    renderMenu();
    await openWithMouse(user);
    await user.click(await screen.findByRole("menuitem", { name: /Run failed/ }));

    await waitFor(() => expect(posted).toBe(true));
    expect(whereAmI()).toBe("/");

    release();
    await waitFor(() => expect(whereAmI()).toBe("/runs/r1"));
  });

  test("clickItem_navigatesEvenWhenThePostFails", async () => {
    const user = userEvent.setup();
    server.use(
      http.get(FEED_PATH, () => HttpResponse.json({ items: [row("n1", { link: "/runs/r1" })], nextCursor: null, unreadCount: 1 })),
      http.post(READ_PATH, () => problem(500, "INTERNAL", "Could not mark notifications as read")),
    );
    renderMenu();
    await openWithMouse(user);

    await user.click(await screen.findByRole("menuitem", { name: /Run failed/ }));

    expect(await screen.findByText("Could not mark notifications as read")).toBeInTheDocument();
    await waitFor(() => expect(whereAmI()).toBe("/runs/r1"));
  });

  test("markAllRead_disabledWhenZeroUnread", async () => {
    const user = userEvent.setup();
    renderMenu(0);
    await openWithMouse(user);

    expect(await screen.findByRole("menuitem", { name: "Mark all read" })).toHaveAttribute("aria-disabled", "true");
  });

  test("markAllRead_postsAllAndKeepsTheMenuOpen", async () => {
    const user = userEvent.setup();
    let body: unknown;
    let reads = 0;
    server.use(
      http.get(FEED_PATH, () => {
        reads += 1;
        return HttpResponse.json(page);
      }),
      http.post(READ_PATH, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ unreadCount: 0 });
      }),
    );
    renderMenu();
    await openWithMouse(user);
    await screen.findByRole("menuitem", { name: /Run failed/ });

    await user.click(screen.getByRole("menuitem", { name: "Mark all read" }));

    await waitFor(() => expect(body).toEqual({ all: true }));
    await waitFor(() => expect(reads).toBe(2));
    expect(screen.getByRole("menu")).toBeInTheDocument();
  });

  test("keyboard_arrowsAndEnterReachARow", async () => {
    const user = userEvent.setup();
    let body: unknown;
    server.use(
      http.get(FEED_PATH, () =>
        HttpResponse.json({
          items: [row("n1", { link: "/runs/r1" }), row("n2", { title: "Second run", link: "/runs/r2" })],
          nextCursor: null,
          unreadCount: 2,
        }),
      ),
      http.post(READ_PATH, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ unreadCount: 1 });
      }),
    );
    const { queryClient } = renderMenu();
    await openWithKeyboard(user, queryClient);

    const first = await screen.findByRole("menuitem", { name: /Run failed/ });
    const second = screen.getByRole("menuitem", { name: /Second run/ });
    await waitFor(() => expect(first).toHaveFocus());
    await user.keyboard("{ArrowDown}");
    expect(second).toHaveFocus();
    await user.keyboard("{ArrowUp}");
    expect(first).toHaveFocus();

    await user.keyboard("{Enter}");

    await waitFor(() => expect(whereAmI()).toBe("/runs/r1"));
    expect(body).toEqual({ ids: ["n1"] });
  });

  test("keyboard_markAllReadIsReachableAndKeepsTheMenuOpen", async () => {
    const user = userEvent.setup();
    let body: unknown;
    server.use(
      http.get(FEED_PATH, () => HttpResponse.json(page)),
      http.post(READ_PATH, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ unreadCount: 0 });
      }),
    );
    const { queryClient } = renderMenu();
    await openWithKeyboard(user, queryClient);
    const markAll = await screen.findByRole("menuitem", { name: "Mark all read" });
    await waitFor(() => expect(screen.getByRole("menuitem", { name: /Run failed/ })).toHaveFocus());

    await user.keyboard("{End}");
    await waitFor(() => expect(markAll).toHaveFocus());
    await user.keyboard("{Enter}");

    await waitFor(() => expect(body).toEqual({ all: true }));
    expect(screen.getByRole("menu")).toBeInTheDocument();
  });

  test("keyboard_markAllReadIsDisabledWhileTheFirstPageLoads", async () => {
    const user = userEvent.setup();
    let release: () => void = () => {};
    const gate = new Promise<void>((resolve) => {
      release = resolve;
    });
    let posts = 0;
    server.use(
      http.get(FEED_PATH, async () => {
        await gate;
        return HttpResponse.json(page);
      }),
      http.post(READ_PATH, () => {
        posts += 1;
        return HttpResponse.json({ unreadCount: 0 });
      }),
    );
    // The stream already says 3 unread while the first page is still on its way.
    renderMenu(3);
    (await screen.findByRole("button", OPENER)).focus();
    await user.keyboard("{Enter}");

    await screen.findByRole("status");
    expect(screen.getByRole("menuitem", { name: "Mark all read" })).toHaveAttribute("aria-disabled", "true");
    // Enter here must not reach "Mark all read", which would mark every row read.
    await user.keyboard("{Enter}");
    await act(() => new Promise((resolve) => setTimeout(resolve, 100)));
    expect(posts).toBe(0);

    release();
    const row = await screen.findByRole("menuitem", { name: /Run failed/ });
    await user.keyboard("{ArrowDown}");
    await waitFor(() => expect(row).toHaveFocus());
  });

  test("keyboard_openInErrorStateFocusesRetry", async () => {
    const user = userEvent.setup();
    server.use(http.get(FEED_PATH, () => problem(500, "INTERNAL", "Notifications are unavailable")));
    const { queryClient } = renderMenu();
    await openWithKeyboard(user, queryClient);

    // Opening refetches the failed query. Retry stays mounted through that, so it keeps the focus Radix gave it.
    await waitFor(() => expect(screen.getByRole("menuitem", { name: "Retry" })).toHaveFocus());
  });

  test("keyboard_retryKeepsFocusWhileTheRetryIsPending", async () => {
    const user = userEvent.setup();
    let mode: "fail" | "hold" | "ok" = "fail";
    let release: () => void = () => {};
    const gate = new Promise<void>((resolve) => {
      release = resolve;
    });
    let posts = 0;
    const bodies: unknown[] = [];
    server.use(
      http.get(FEED_PATH, async () => {
        if (mode === "fail") return problem(500, "INTERNAL", "Notifications are unavailable");
        if (mode === "hold") await gate;
        return HttpResponse.json(page);
      }),
      http.post(READ_PATH, async ({ request }) => {
        posts += 1;
        bodies.push(await request.json());
        return HttpResponse.json({ unreadCount: 0 });
      }),
    );
    const { queryClient } = renderMenu();
    await openWithKeyboard(user, queryClient);
    const retry = await screen.findByRole("menuitem", { name: "Retry" });
    await waitFor(() => expect(retry).toHaveFocus());

    mode = "hold";
    await user.keyboard("{Enter}");
    // The retry is pending: the error state is gone and the skeleton shows, but the same Retry item stays focused.
    await screen.findByRole("status");
    expect(screen.getByRole("menuitem", { name: "Retry" })).toBe(retry);
    expect(retry).toHaveFocus();

    // A second Enter runs Retry again. It must not reach "Mark all read", which would mark every row read.
    await user.keyboard("{Enter}");
    expect(retry).toHaveFocus();
    expect(posts).toBe(0);

    mode = "ok";
    release();
    const row = await screen.findByRole("menuitem", { name: /Run failed/ });
    // Once the rows are in, Retry is gone and focus moves to the first row, not to "Mark all read".
    await waitFor(() => expect(row).toHaveFocus());
    expect(screen.queryByRole("menuitem", { name: "Retry" })).toBeNull();
    expect(screen.getByRole("menuitem", { name: "Mark all read" })).not.toHaveFocus();

    await user.keyboard("{Enter}");
    await waitFor(() => expect(bodies).toEqual([{ ids: ["n1"] }]));
  });

  test("keyboard_retryIsReachableAndReloadsTheFeed", async () => {
    const user = userEvent.setup();
    let failing = true;
    server.use(
      http.get(FEED_PATH, () =>
        failing ? problem(500, "INTERNAL", "Notifications are unavailable") : HttpResponse.json(page),
      ),
    );
    const { queryClient } = renderMenu();
    await openWithKeyboard(user, queryClient);

    const retry = await screen.findByRole("menuitem", { name: "Retry" });
    await waitFor(() => expect(retry).toHaveFocus());
    failing = false;
    await user.keyboard("{Enter}");

    const row = await screen.findByRole("menuitem", { name: /Run failed/ });
    await waitFor(() => expect(row).toHaveFocus());
    expect(screen.getByRole("menu")).toBeInTheDocument();
  });
});
