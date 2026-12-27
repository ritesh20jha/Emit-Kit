import { onlineManager, QueryClient, QueryClientProvider, useQuery } from "@tanstack/react-query";
import { act, cleanup, render, renderHook, screen, waitFor } from "@testing-library/react";
import { http, HttpResponse } from "msw";
import type { ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, test, vi } from "vitest";
import type { components } from "@/lib/api/generated/schema";
import { server } from "@/test/msw/server";
import { Toaster, ThemeProvider, toast } from "@/ui";
import { notificationsQuery, useMarkRead } from "./api";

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
