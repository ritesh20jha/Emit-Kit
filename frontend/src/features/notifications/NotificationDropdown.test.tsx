import { onlineManager, QueryClient, QueryClientProvider, useQuery } from "@tanstack/react-query";
import { act, render, renderHook, screen, waitFor } from "@testing-library/react";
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
  // A test must not leave React or library warnings behind.
  for (const spy of consoleSpies) {
    expect(spy).not.toHaveBeenCalled();
    spy.mockRestore();
  }
  onlineManager.setOnline(true);
  toast.dismiss();
});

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
});
