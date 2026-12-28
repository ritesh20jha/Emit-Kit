import { act, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { onlineManager } from "@tanstack/react-query";
import { errorMessages } from "@/lib/api/errorMessages";
import type { components } from "@/lib/api/generated/schema";
import {
  adminDlqHandler,
  adminHealthHandler,
  dlqFixture,
  type DlqListResponse,
  freshDeadLetter,
  healthFixture,
} from "@/test/msw/handlers/admin";
import { defaultMe } from "@/test/msw/handlers/me";
import { server } from "@/test/msw/server";
import { renderRoute, stubViewport } from "@/test/renderRoute";
import { toast } from "@/ui";

const DLQ_PATH = "/api/v1/admin/dlq";
const HEALTH_PATH = "/api/v1/admin/health";
const REQUEUE_PATH = "/api/v1/admin/dlq/generation.dlq/requeue";
const DISCARD_PATH = "/api/v1/admin/dlq/generation.dlq/discard";
const REJECTED_ID = "3f9c0a1b2d4e5f60718293a4b5c6d7e8";
const INTERNAL_FAILURE = { type: "about:blank", title: "Server error", status: 500, code: "INTERNAL" };
const NOT_FOUND = { type: "about:blank", title: "Not found", status: 404, code: "NOT_FOUND" };

/** An operator who may open the page: a platform admin with the OPS_HEALTH flag on. */
function signedInOperator() {
  const features: components["schemas"]["FeatureFlag"][] = ["OPS_HEALTH"];
  server.use(http.get("/api/v1/me", () => HttpResponse.json({ ...defaultMe, isPlatformAdmin: true, features })));
}

function failure(body: object = INTERNAL_FAILURE, status = 500): Response {
  return HttpResponse.json(body, { status });
}

/** Serves the dead-letter list. Tests change what it returns to model a poll that moves on. */
function serveDlq(body: () => Response | DlqListResponse) {
  server.use(
    http.get(DLQ_PATH, () => {
      const result = body();
      return result instanceof Response ? result : HttpResponse.json(result);
    }),
  );
}

/** Records each action's body. `respond` may return a failure; without one the action succeeds. */
function serveAction(path: string, respond: () => Response | undefined = () => undefined) {
  const bodies: unknown[] = [];
  server.use(
    http.post(path, async ({ request }) => {
      bodies.push(await request.json());
      return respond() ?? new HttpResponse(null, { status: 204 });
    }),
  );
  return bodies;
}

/** The dead-letter panel: its heading and content share one container. */
async function dlqSection(): Promise<HTMLElement> {
  const heading = await screen.findByRole("heading", { level: 2, name: "Dead-letter queue" });
  const panel = heading.parentElement;
  if (panel === null) throw new Error("The dead-letter heading has no panel around it.");
  return panel;
}

beforeEach(() => {
  stubViewport();
  // Toasts live in a module-level store, so one test's toast would show in the next test without this.
  toast.dismiss();
  signedInOperator();
  server.use(adminHealthHandler, adminDlqHandler);
});

afterEach(() => {
  vi.useRealTimers();
  onlineManager.setOnline(true);
});

it("lists a dead-lettered message with its run link, death reason and count", async () => {
  renderRoute("/admin/health");

  const row = await screen.findByRole("row", { name: /3f9c0a1b/ });
  expect(within(row).getByRole("link", { name: "01JXRUN1" })).toHaveAttribute("href", "/runs/01JXRUN1");
  expect(within(row).getByText("rejected")).toBeInTheDocument();
  expect(within(row).getByRole("cell", { name: "3" })).toBeInTheDocument();
  expect(screen.queryByText(/Showing the first 50/)).not.toBeInTheDocument();
});

it("shows a dash for a message with no run and no death reason", async () => {
  renderRoute("/admin/health");

  const row = await screen.findByRole("row", { name: /b71d2e4f/ });
  expect(within(row).getAllByText("—")).toHaveLength(2);
  expect(within(row).getByRole("cell", { name: "0" })).toBeInTheDocument();
  expect(within(row).queryByRole("link")).not.toBeInTheDocument();
});

it("a truncated list says only the first 50 are shown", async () => {
  serveDlq(() => ({ ...dlqFixture, truncated: true }));
  renderRoute("/admin/health");

  expect(await screen.findByText("Showing the first 50 messages.")).toBeInTheDocument();
});

it("an empty dead-letter queue shows the empty message", async () => {
  serveDlq(() => ({ ...dlqFixture, messages: [] }));
  renderRoute("/admin/health");

  expect(await screen.findByText("The dead-letter queue is empty.")).toBeInTheDocument();
  expect(screen.queryByRole("table", { name: "Dead-letter queue" })).not.toBeInTheDocument();
});

it("requeue asks first, then posts the message id and says so", async () => {
  const bodies = serveAction(REQUEUE_PATH);
  renderRoute("/admin/health");

  await userEvent.click(await screen.findByRole("button", { name: "Requeue message 3f9c0a1b" }));
  const dialog = await screen.findByRole("dialog");
  expect(within(dialog).getByText("Requeue this job?")).toBeInTheDocument();
  expect(dialog).toHaveAccessibleDescription(
    "It goes back on the generation queue with its original payload. Message 3f9c0a1b, run 01JXRUN1.",
  );
  expect(bodies).toHaveLength(0);

  await userEvent.click(within(dialog).getByRole("button", { name: "Requeue" }));
  expect(await screen.findByText("Message requeued.")).toBeInTheDocument();
  expect(bodies).toEqual([{ messageId: REJECTED_ID }]);
});

it("cancelling sends nothing and returns focus to the button that opened the dialog", async () => {
  const bodies = serveAction(DISCARD_PATH);
  renderRoute("/admin/health");

  const opener = await screen.findByRole("button", { name: "Discard message 3f9c0a1b" });
  await userEvent.click(opener);
  await userEvent.click(within(await screen.findByRole("dialog")).getByRole("button", { name: "Cancel" }));

  await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
  await waitFor(() => expect(opener).toHaveFocus());
  expect(bodies).toHaveLength(0);
});

it("discard confirms first, then posts to the discard route", async () => {
  const bodies = serveAction(DISCARD_PATH);
  renderRoute("/admin/health");

  await userEvent.click(await screen.findByRole("button", { name: "Discard message 3f9c0a1b" }));
  const dialog = await screen.findByRole("dialog");
  expect(within(dialog).getByText("Discard this job?")).toBeInTheDocument();
  expect(dialog).toHaveAccessibleDescription(
    "It is removed from the queue and not run again. This cannot be undone. Message 3f9c0a1b, run 01JXRUN1.",
  );

  await userEvent.click(within(dialog).getByRole("button", { name: "Discard" }));
  expect(await screen.findByText("Message discarded.")).toBeInTheDocument();
  expect(bodies).toEqual([{ messageId: REJECTED_ID }]);
});

it("a 404 says the message is gone, refreshes the list and moves focus to the panel", async () => {
  let listCalls = 0;
  serveDlq(() => {
    listCalls += 1;
    return dlqFixture;
  });
  serveAction(REQUEUE_PATH, () => failure(NOT_FOUND, 404));
  renderRoute("/admin/health");

  await userEvent.click(await screen.findByRole("button", { name: "Requeue message 3f9c0a1b" }));
  const callsBefore = listCalls;
  await userEvent.click(within(await screen.findByRole("dialog")).getByRole("button", { name: "Requeue" }));

  expect(await screen.findByText("That message is no longer in the queue.")).toBeInTheDocument();
  await waitFor(() => expect(listCalls).toBeGreaterThan(callsBefore));
  expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
  await waitFor(() => expect(screen.getByRole("heading", { level: 2, name: "Dead-letter queue" })).toHaveFocus());
});

it("a 500 on requeue shows the error toast, closes the dialog and returns focus to the opener", async () => {
  serveAction(REQUEUE_PATH, () => failure());
  renderRoute("/admin/health");

  const opener = await screen.findByRole("button", { name: "Requeue message 3f9c0a1b" });
  await userEvent.click(opener);
  await userEvent.click(within(await screen.findByRole("dialog")).getByRole("button", { name: "Requeue" }));

  expect(await screen.findByText(errorMessages.INTERNAL)).toBeInTheDocument();
  await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
  await waitFor(() => expect(opener).toHaveFocus());
});

it("a failed dead-letter list shows its own error while the health panels still render", async () => {
  serveDlq(() => failure());
  renderRoute("/admin/health");

  const section = await dlqSection();
  expect(await within(section).findByRole("button", { name: "Retry" })).toBeInTheDocument();
  expect(within(section).getByText("INTERNAL")).toBeInTheDocument();
  expect(await screen.findByRole("table", { name: "Queues" })).toBeInTheDocument();
  expect(screen.getByRole("heading", { level: 2, name: "Workers" })).toBeInTheDocument();
});

it("a failed health request leaves the dead-letter list on screen", async () => {
  server.use(http.get(HEALTH_PATH, () => failure()));
  renderRoute("/admin/health");

  // Wait for the page's own error first: the list must render while the health error is on screen.
  expect(await screen.findByRole("button", { name: "Retry" })).toBeInTheDocument();
  expect(await screen.findByRole("table", { name: "Dead-letter queue" })).toBeInTheDocument();
  expect(screen.getByRole("row", { name: /3f9c0a1b/ })).toBeInTheDocument();
});

it("a poll that fails keeps the last messages and shows the refresh line in the panel", async () => {
  let failing = false;
  serveDlq(() => (failing ? failure() : dlqFixture));
  vi.useFakeTimers({ shouldAdvanceTime: true });
  renderRoute("/admin/health");
  await screen.findByRole("row", { name: /3f9c0a1b/ });

  failing = true;
  await act(() => vi.advanceTimersByTimeAsync(10_000));

  const section = await dlqSection();
  expect(await within(section).findByRole("alert")).toHaveTextContent(
    "Could not refresh. Showing the last data received.",
  );
  expect(within(section).getByRole("row", { name: /3f9c0a1b/ })).toBeInTheDocument();
});

it("a poll that removes the row while its dialog is open leaves the dialog usable", async () => {
  let rejectedGone = false;
  serveDlq(() => (rejectedGone ? { ...dlqFixture, messages: [freshDeadLetter] } : dlqFixture));
  const bodies = serveAction(REQUEUE_PATH);
  vi.useFakeTimers({ shouldAdvanceTime: true });
  const user = userEvent.setup({ advanceTimers: (ms) => vi.advanceTimersByTime(ms) });
  renderRoute("/admin/health");

  await user.click(await screen.findByRole("button", { name: "Requeue message 3f9c0a1b" }));
  const dialog = await screen.findByRole("dialog");
  rejectedGone = true;
  await act(() => vi.advanceTimersByTimeAsync(10_000));
  await waitFor(() => expect(screen.queryByRole("row", { name: /3f9c0a1b/ })).not.toBeInTheDocument());

  expect(within(dialog).getByText("Requeue this job?")).toBeInTheDocument();
  await user.click(within(dialog).getByRole("button", { name: "Requeue" }));
  expect(await screen.findByText("Message requeued.")).toBeInTheDocument();
  expect(bodies).toEqual([{ messageId: REJECTED_ID }]);
});

it("a second click on confirm while the request is pending sends it once", async () => {
  let release = () => {};
  const released = new Promise<void>((resolve) => {
    release = resolve;
  });
  const bodies: unknown[] = [];
  server.use(
    http.post(REQUEUE_PATH, async ({ request }) => {
      bodies.push(await request.json());
      await released;
      return new HttpResponse(null, { status: 204 });
    }),
  );
  renderRoute("/admin/health");

  await userEvent.click(await screen.findByRole("button", { name: "Requeue message 3f9c0a1b" }));
  const confirm = within(await screen.findByRole("dialog")).getByRole("button", { name: "Requeue" });
  await userEvent.click(confirm);
  await waitFor(() => expect(confirm).toHaveAttribute("aria-busy", "true"));
  await userEvent.click(confirm);
  release();

  expect(await screen.findByText("Message requeued.")).toBeInTheDocument();
  expect(bodies).toHaveLength(1);
});

it("after a successful discard whose row has gone, focus goes to the panel heading, not the body", async () => {
  let discarded = false;
  serveDlq(() => (discarded ? { ...dlqFixture, messages: [freshDeadLetter] } : dlqFixture));
  serveAction(DISCARD_PATH, () => {
    discarded = true;
    return undefined;
  });
  renderRoute("/admin/health");

  await userEvent.click(await screen.findByRole("button", { name: "Discard message 3f9c0a1b" }));
  await userEvent.click(within(await screen.findByRole("dialog")).getByRole("button", { name: "Discard" }));

  expect(await screen.findByText("Message discarded.")).toBeInTheDocument();
  await waitFor(() => expect(screen.queryByRole("row", { name: /3f9c0a1b/ })).not.toBeInTheDocument());
  await waitFor(() => expect(screen.getByRole("heading", { level: 2, name: "Dead-letter queue" })).toHaveFocus());
});

it("a successful action refetches the health snapshot", async () => {
  let healthCalls = 0;
  server.use(
    http.get(HEALTH_PATH, () => {
      healthCalls += 1;
      return HttpResponse.json(healthFixture);
    }),
  );
  serveAction(DISCARD_PATH);
  renderRoute("/admin/health");

  await userEvent.click(await screen.findByRole("button", { name: "Discard message 3f9c0a1b" }));
  const callsBefore = healthCalls;
  await userEvent.click(within(await screen.findByRole("dialog")).getByRole("button", { name: "Discard" }));

  await waitFor(() => expect(healthCalls).toBeGreaterThan(callsBefore));
});

it("a 500 on requeue refetches the list", async () => {
  let listCalls = 0;
  serveDlq(() => {
    listCalls += 1;
    return dlqFixture;
  });
  serveAction(REQUEUE_PATH, () => failure());
  renderRoute("/admin/health");

  await userEvent.click(await screen.findByRole("button", { name: "Requeue message 3f9c0a1b" }));
  const callsBefore = listCalls;
  await userEvent.click(within(await screen.findByRole("dialog")).getByRole("button", { name: "Requeue" }));

  expect(await screen.findByText(errorMessages.INTERNAL)).toBeInTheDocument();
  await waitFor(() => expect(listCalls).toBeGreaterThan(callsBefore));
});

it("the dialog closes on the response, without waiting for a slow list refetch", async () => {
  let release = () => {};
  const released = new Promise<void>((resolve) => {
    release = resolve;
  });
  let listCalls = 0;
  server.use(
    http.get(DLQ_PATH, async () => {
      listCalls += 1;
      // The first read answers at once; the refetch that follows the action is held until the test releases it.
      if (listCalls > 1) await released;
      return HttpResponse.json(dlqFixture);
    }),
  );
  serveAction(REQUEUE_PATH);
  renderRoute("/admin/health");

  try {
    await userEvent.click(await screen.findByRole("button", { name: "Requeue message 3f9c0a1b" }));
    await userEvent.click(within(await screen.findByRole("dialog")).getByRole("button", { name: "Requeue" }));

    expect(await screen.findByText("Message requeued.")).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
    expect(listCalls).toBe(2);
  } finally {
    release();
  }
});

it("the toast still appears when the user leaves the page while the request is pending", async () => {
  let release = () => {};
  const released = new Promise<void>((resolve) => {
    release = resolve;
  });
  server.use(
    http.post(REQUEUE_PATH, async () => {
      await released;
      return new HttpResponse(null, { status: 204 });
    }),
  );
  const router = renderRoute("/admin/health");

  try {
    await userEvent.click(await screen.findByRole("button", { name: "Requeue message 3f9c0a1b" }));
    await userEvent.click(within(await screen.findByRole("dialog")).getByRole("button", { name: "Requeue" }));
    await act(() => router.navigate({ href: "/login" }));
    await waitFor(() => expect(screen.queryByRole("heading", { name: "Health" })).not.toBeInTheDocument());

    release();
    expect(await screen.findByText("Message requeued.")).toBeInTheDocument();
  } finally {
    release();
  }
});

it("when a poll drops the row and the user then cancels, focus lands on the panel heading", async () => {
  let rejectedGone = false;
  serveDlq(() => (rejectedGone ? { ...dlqFixture, messages: [freshDeadLetter] } : dlqFixture));
  vi.useFakeTimers({ shouldAdvanceTime: true });
  const user = userEvent.setup({ advanceTimers: (ms) => vi.advanceTimersByTime(ms) });
  renderRoute("/admin/health");

  await user.click(await screen.findByRole("button", { name: "Discard message 3f9c0a1b" }));
  const dialog = await screen.findByRole("dialog");
  rejectedGone = true;
  await act(() => vi.advanceTimersByTimeAsync(10_000));
  await waitFor(() => expect(screen.queryByRole("row", { name: /3f9c0a1b/ })).not.toBeInTheDocument());

  await user.click(within(dialog).getByRole("button", { name: "Cancel" }));
  await waitFor(() => expect(screen.getByRole("heading", { level: 2, name: "Dead-letter queue" })).toHaveFocus());
});

it("a dialog for a message with no run names only the message", async () => {
  serveAction(DISCARD_PATH);
  renderRoute("/admin/health");

  await userEvent.click(await screen.findByRole("button", { name: "Discard message b71d2e4f" }));
  expect(await screen.findByRole("dialog")).toHaveAccessibleDescription(
    "It is removed from the queue and not run again. This cannot be undone. Message b71d2e4f.",
  );
});

it("the list asks for the generation dead-letter queue", async () => {
  const queues: (string | null)[] = [];
  server.use(
    http.get(DLQ_PATH, ({ request }) => {
      queues.push(new URL(request.url).searchParams.get("queue"));
      return HttpResponse.json(dlqFixture);
    }),
  );
  renderRoute("/admin/health");

  await screen.findByRole("row", { name: /3f9c0a1b/ });
  expect(queues[0]).toBe("generation.dlq");
});

it("a discard made offline fails at once and is not sent again after reconnecting", async () => {
  const bodies: unknown[] = [];
  server.use(
    http.post(DISCARD_PATH, async ({ request }) => {
      bodies.push(await request.json());
      return HttpResponse.error();
    }),
  );
  renderRoute("/admin/health");

  await userEvent.click(await screen.findByRole("button", { name: "Discard message 3f9c0a1b" }));
  onlineManager.setOnline(false);
  await userEvent.click(within(await screen.findByRole("dialog")).getByRole("button", { name: "Discard" }));

  expect(await screen.findByText("Something went wrong. Try again.")).toBeInTheDocument();
  await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
  expect(bodies).toHaveLength(1);

  onlineManager.setOnline(true);
  await act(() => new Promise((resolve) => setTimeout(resolve, 50)));
  expect(bodies).toHaveLength(1);
});

it("a poll made offline shows the refresh line rather than old numbers passing as current", async () => {
  let offline = false;
  server.use(
    http.get(DLQ_PATH, () => (offline ? HttpResponse.error() : HttpResponse.json(dlqFixture))),
  );
  vi.useFakeTimers({ shouldAdvanceTime: true });
  renderRoute("/admin/health");
  await screen.findByRole("row", { name: /3f9c0a1b/ });

  offline = true;
  onlineManager.setOnline(false);
  await act(() => vi.advanceTimersByTimeAsync(10_000));

  const section = await dlqSection();
  expect(await within(section).findByRole("alert")).toHaveTextContent(
    "Could not refresh. Showing the last data received.",
  );
  expect(within(section).getByRole("row", { name: /3f9c0a1b/ })).toBeInTheDocument();
});

