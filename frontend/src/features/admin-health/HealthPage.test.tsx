import { act, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { components } from "@/lib/api/generated/schema";
import {
  adminDlqHandler,
  adminHealthHandler,
  deadLetterQueue,
  type HealthResponse,
  healthFixture,
  healthyWorker,
} from "@/test/msw/handlers/admin";
import { defaultMe } from "@/test/msw/handlers/me";
import { server } from "@/test/msw/server";
import { renderRoute, stubViewport } from "@/test/renderRoute";
import { formatDateTime } from "@/lib/utils/dates";

const HEALTH_PATH = "/api/v1/admin/health";
const INTERNAL_FAILURE = { type: "about:blank", title: "Server error", status: 500, code: "INTERNAL" };

/** An operator who may open the page: a platform admin with the OPS_HEALTH flag on. */
function signedInOperator() {
  const features: components["schemas"]["FeatureFlag"][] = ["OPS_HEALTH"];
  server.use(http.get("/api/v1/me", () => HttpResponse.json({ ...defaultMe, isPlatformAdmin: true, features })));
}

/** Serves the given health body. Tests change it between requests to simulate a poll that fails or recovers. */
function serveHealth(body: () => Response | HealthResponse) {
  server.use(
    http.get(HEALTH_PATH, () => {
      const result = body();
      return result instanceof Response ? result : HttpResponse.json(result);
    }),
  );
}

function failure(): Response {
  return HttpResponse.json(INTERNAL_FAILURE, { status: 500 });
}

beforeEach(() => {
  stubViewport();
  signedInOperator();
  server.use(adminDlqHandler);
});

afterEach(() => {
  vi.useRealTimers();
});

it("lists the five queues with messages and consumers", async () => {
  server.use(adminHealthHandler);
  renderRoute("/admin/health");

  const row = await screen.findByRole("row", { name: /generation\.jobs/ });
  expect(within(row).getByText("14")).toBeInTheDocument();
  expect(within(row).getByText("2")).toBeInTheDocument(); // consumers
  for (const name of ["generation.retry.10s", "generation.retry.60s", "generation.retry.300s", "generation.dlq"]) {
    expect(screen.getByRole("row", { name: new RegExp(name.replace(/\./g, "\\.")) })).toBeInTheDocument();
  }
});

it("lists the dead-letter queue last whatever order the API returns", async () => {
  const otherQueues = healthFixture.rabbitmq.queues.filter((queue) => queue.name !== deadLetterQueue.name);
  serveHealth(() => ({
    ...healthFixture,
    rabbitmq: { available: true, queues: [deadLetterQueue, ...otherQueues] },
  }));
  renderRoute("/admin/health");

  const table = await screen.findByRole("table", { name: "Queues" });
  const rows = within(table).getAllByRole("row");
  expect(rows.at(-1)).toHaveTextContent("generation.dlq");
});

it("shows an error and no queue table when RabbitMQ is unavailable, and keeps the other panels", async () => {
  serveHealth(() => ({ ...healthFixture, rabbitmq: { available: false, queues: [] } }));
  renderRoute("/admin/health");

  expect(await screen.findByText("RabbitMQ is unreachable")).toBeInTheDocument();
  expect(screen.queryByRole("table", { name: "Queues" })).not.toBeInTheDocument();
  expect(await screen.findByRole("row", { name: /worker-7f3a/ })).toBeInTheDocument();
  expect(screen.getByRole("cell", { name: "412" })).toBeInTheDocument();
});

it("lists workers with their in-flight run ids and slot counts", async () => {
  server.use(adminHealthHandler);
  renderRoute("/admin/health");

  const row = await screen.findByRole("row", { name: /worker-7f3a/ });
  expect(within(row).getByText("1 / 4")).toBeInTheDocument();
  expect(within(row).getByRole("link", { name: "01JXRUN1" })).toHaveAttribute("href", "/runs/01JXRUN1");
});

it("shows a dash for a worker with no in-flight runs", async () => {
  serveHealth(() => ({
    ...healthFixture,
    workers: [{ ...healthyWorker, inFlightRunIds: [] }],
  }));
  renderRoute("/admin/health");

  const row = await screen.findByRole("row", { name: /worker-7f3a/ });
  expect(within(row).getByText("—")).toBeInTheDocument();
});

it("shows the empty workers message with the sandbox totals at 0 / 0", async () => {
  serveHealth(() => ({ ...healthFixture, workers: [], sandbox: { used: 0, total: 0, waiting: 0 } }));
  renderRoute("/admin/health");

  expect(await screen.findByText("No workers are reporting.")).toBeInTheDocument();
  expect(screen.getByText("Sandbox slots")).toBeInTheDocument();
  expect(screen.getByText("0 / 0")).toBeInTheDocument();
});

it("lists GitHub quota readings with the reset time in local time", async () => {
  server.use(adminHealthHandler);
  renderRoute("/admin/health");

  expect(await screen.findByRole("cell", { name: "412" })).toBeInTheDocument();
  const resets = document.querySelector('time[datetime="2026-12-28T11:00:00Z"]');
  expect(resets).toHaveTextContent(formatDateTime("2026-12-28T11:00:00Z"));
});

it("shows the empty quota message when there are no readings", async () => {
  serveHealth(() => ({ ...healthFixture, github: [] }));
  renderRoute("/admin/health");

  expect(await screen.findByText("No quota readings yet.")).toBeInTheDocument();
});

it("gives each panel a visible second-level heading", async () => {
  server.use(adminHealthHandler);
  renderRoute("/admin/health");

  await screen.findByRole("row", { name: /generation\.jobs/ });
  for (const name of ["Queues", "Workers", "GitHub quota"]) {
    expect(screen.getByRole("heading", { level: 2, name })).toBeInTheDocument();
  }
});

it("refetches the health data every 10 seconds", async () => {
  let healthCalls = 0;
  serveHealth(() => {
    healthCalls += 1;
    return healthFixture;
  });
  vi.useFakeTimers({ shouldAdvanceTime: true });
  try {
    renderRoute("/admin/health");
    await screen.findByRole("row", { name: /generation\.jobs/ });
    expect(healthCalls).toBe(1);

    await act(() => vi.advanceTimersByTimeAsync(10_000));
    expect(healthCalls).toBe(2);
  } finally {
    vi.useRealTimers();
  }
});

it("shows a loading skeleton in each panel before the first response", async () => {
  server.use(http.get(HEALTH_PATH, () => new Promise(() => {})));
  renderRoute("/admin/health");

  // The dead-letter list answers, so only the three health panels are still loading.
  await screen.findByRole("table", { name: "Dead-letter queue" });
  expect(screen.getAllByTestId("admin-health-skeleton")).toHaveLength(3);
  expect(document.querySelectorAll('[aria-busy="true"]')).toHaveLength(3);
});

it("shows one error with Retry when the first health request fails", async () => {
  let calls = 0;
  serveHealth(() => {
    calls += 1;
    return calls === 1 ? failure() : healthFixture;
  });
  renderRoute("/admin/health");

  const retry = await screen.findByRole("button", { name: "Retry" });
  expect(screen.getAllByRole("alert")).toHaveLength(1);
  await userEvent.click(retry);
  expect(await screen.findByRole("row", { name: /generation\.jobs/ })).toBeInTheDocument();
});

it("keeps the last data and shows a refresh alert when a poll fails, then clears it", async () => {
  let failing = false;
  serveHealth(() => (failing ? failure() : healthFixture));
  vi.useFakeTimers({ shouldAdvanceTime: true });
  try {
    renderRoute("/admin/health");
    await screen.findByRole("row", { name: /generation\.jobs/ });

    failing = true;
    await act(() => vi.advanceTimersByTimeAsync(10_000));
    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent("Could not refresh. Showing the last data received.");
    expect(alert).toHaveTextContent("INTERNAL");
    expect(screen.getByRole("row", { name: /generation\.jobs/ })).toBeInTheDocument();

    failing = false;
    await act(() => vi.advanceTimersByTimeAsync(10_000));
    await waitFor(() => expect(screen.queryByRole("alert")).not.toBeInTheDocument());
  } finally {
    vi.useRealTimers();
  }
});

it("keeps the error and its Retry on screen while a retry is in flight, then shows the data when it arrives", async () => {
  let calls = 0;
  let releaseSecondCall = () => {};
  const secondCallDone = new Promise<void>((resolve) => {
    releaseSecondCall = resolve;
  });
  server.use(
    http.get(HEALTH_PATH, async () => {
      calls += 1;
      if (calls === 1) return failure();
      // The poll after the failure hangs until the test releases it, as a slow or stalled request would.
      if (calls === 2) await secondCallDone;
      return HttpResponse.json(healthFixture);
    }),
  );
  vi.useFakeTimers({ shouldAdvanceTime: true });
  try {
    renderRoute("/admin/health");
    const retry = await screen.findByRole("button", { name: "Retry" });

    await act(() => vi.advanceTimersByTimeAsync(10_000));
    expect(calls).toBe(2);
    expect(screen.getByRole("button", { name: "Retry" })).toBe(retry);
    expect(screen.getByText("INTERNAL")).toBeInTheDocument();
    expect(screen.queryByTestId("admin-health-skeleton")).not.toBeInTheDocument();

    releaseSecondCall();
    expect(await screen.findByRole("table", { name: "Queues" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Retry" })).not.toBeInTheDocument();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
  } finally {
    releaseSecondCall();
    vi.useRealTimers();
  }
});

it("refetches the health data when the RabbitMQ-unreachable Retry is clicked", async () => {
  let calls = 0;
  serveHealth(() => {
    calls += 1;
    return calls === 1 ? { ...healthFixture, rabbitmq: { available: false, queues: [] } } : healthFixture;
  });
  renderRoute("/admin/health");

  await userEvent.click(await screen.findByRole("button", { name: "Retry" }));
  expect(await screen.findByRole("table", { name: "Queues" })).toBeInTheDocument();
  expect(calls).toBe(2);
});

/** The messages cell of the dead-letter row, which the queue table sorts last. */
function deadLetterMessages(table: HTMLElement) {
  const row = within(table).getAllByRole("row").at(-1);
  const messages = row && within(row).getAllByRole("cell").at(1);
  if (messages === undefined) throw new Error("The dead-letter row has no messages cell.");
  return messages;
}

it("flags a non-empty dead-letter queue with the failed badge", async () => {
  server.use(adminHealthHandler);
  renderRoute("/admin/health");

  const messages = deadLetterMessages(await screen.findByRole("table", { name: "Queues" }));
  expect(messages).toHaveTextContent(/^2$/);
  expect(messages.firstElementChild).toHaveClass("text-status-failed");
});

it("shows an empty dead-letter queue as a plain number", async () => {
  serveHealth(() => ({
    ...healthFixture,
    rabbitmq: {
      available: true,
      queues: healthFixture.rabbitmq.queues.map((queue) => (queue.name === deadLetterQueue.name ? { ...queue, messages: 0 } : queue)),
    },
  }));
  renderRoute("/admin/health");

  const messages = deadLetterMessages(await screen.findByRole("table", { name: "Queues" }));
  expect(messages).toHaveTextContent(/^0$/);
  expect(messages.querySelector(".text-status-failed")).toBeNull();
});
