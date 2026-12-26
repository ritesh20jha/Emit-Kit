import { screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { afterEach, beforeEach, expect, test } from "vitest";
import { projectHandlers } from "@/test/msw/handlers/projects";
import { multiSpecHandlers } from "@/test/msw/handlers/spec-sources";
import { server } from "@/test/msw/server";
import { renderRoute, stubViewport } from "@/test/renderRoute";

const SNAPSHOTS = [
  { id: "s3", contentHash: "a1b2c3d4e5", createdAt: "2026-11-10T09:00:00Z", infoVersion: "1.4.0" },
  { id: "s2", contentHash: "f6e5d4c3b2", createdAt: "2026-11-05T09:00:00Z", infoVersion: "1.3.0" },
  { id: "s1", contentHash: "0a9b8c7d6e", createdAt: "2026-11-01T09:00:00Z", infoVersion: null },
];

const DIFF = {
  added: [{ method: "get", operationId: "listInvoices", path: "/invoices" }],
  removed: [{ method: "delete", operationId: "deleteInvoice", path: "/invoices/{id}" }],
  modified: [
    {
      op: { method: "post", operationId: "createInvoice", path: "/invoices" },
      changes: [{ breaking: false, kind: "DESCRIPTION_CHANGED", location: "requestBody" }],
    },
    {
      op: { method: "get", operationId: "getInvoice", path: "/invoices/{id}" },
      changes: [{ breaking: true, kind: "RESPONSE_PROPERTY_REMOVED", location: "responses.200.total" }],
    },
  ],
};

// jsdom lacks the pointer-capture and scroll APIs that Radix Select calls when it opens.
Element.prototype.hasPointerCapture = () => false;
Element.prototype.releasePointerCapture = () => {};
Element.prototype.scrollIntoView = () => {};

beforeEach(() => {
  stubViewport();
  server.use(
    ...projectHandlers,
    http.get("/api/v1/projects/:id/spec/snapshots", () => HttpResponse.json(SNAPSHOTS)),
    http.get("/api/v1/projects/:id/spec/diff", () => HttpResponse.json(DIFF)),
  );
});

test("diff page reads from/to from the URL", async () => {
  let requested = new URLSearchParams();
  server.use(
    http.get("/api/v1/projects/:id/spec/diff", ({ request }) => {
      requested = new URL(request.url).searchParams;
      return HttpResponse.json(DIFF);
    }),
  );
  renderRoute("/projects/p1/diff?from=s1&to=s2");

  // The first render also loads the lazy page module, which is slow on a busy machine.
  await screen.findByRole("region", { name: "Changes" }, { timeout: 3000 });
  expect(requested.get("from")).toBe("s1");
  expect(requested.get("to")).toBe("s2");
});

test("breaking changes listed first", async () => {
  renderRoute("/projects/p1/diff");

  const changes = await screen.findByRole("region", { name: "Changes" });
  const headings = within(changes).getAllByRole("heading").map((heading) => heading.textContent);
  expect(headings).toEqual(["Breaking changes", "Added", "Removed", "Modified"]);
  const firstItem = within(changes).getAllByRole("listitem")[0];
  expect(firstItem).toHaveTextContent("getInvoice");
  expect(firstItem).toHaveTextContent("Breaking");
});

test("only added operations are labelled as additions; change lines are context", async () => {
  renderRoute("/projects/p1/diff");
  const lines = await screen.findByRole("group", { name: "Changed lines, old and new" });

  expect(within(lines).getByText("DELETE /invoices/{id} (deleteInvoice)").parentElement).toHaveTextContent("Removed:");
  expect(within(lines).getByText("GET /invoices (listInvoices)").parentElement).toHaveTextContent("Added:");
  for (const line of within(lines).getAllByText("RESPONSE_PROPERTY_REMOVED at responses.200.total")) {
    expect(line.parentElement).not.toHaveTextContent(/Added:|Removed:/);
  }
});

afterEach(() => server.events.removeAllListeners());

test("diff requests use the selected source", async () => {
  const requested: { path: string; specSource: string | null }[] = [];
  server.events.on("request:start", ({ request }) => {
    const url = new URL(request.url);
    requested.push({ path: url.pathname, specSource: url.searchParams.get("specSource") });
  });
  server.use(...multiSpecHandlers());
  renderRoute("/projects/p1/diff?source=ledger");

  await screen.findByRole("region", { name: "Changes" }, { timeout: 3000 });
  const specRequests = requested.filter((request) => request.path.startsWith("/api/v1/projects/p1/spec/"));
  expect(new Set(specRequests.map((request) => request.path))).toEqual(
    new Set(["/api/v1/projects/p1/spec/snapshots", "/api/v1/projects/p1/spec/diff"]),
  );
  expect([...new Set(specRequests.map((request) => request.specSource))]).toEqual(["src-ledger"]);
});

test("changing a version keeps ?source=", async () => {
  const user = userEvent.setup();
  server.use(...multiSpecHandlers());
  const router = renderRoute("/projects/p1/diff?source=ledger");

  await user.click(await screen.findByRole("combobox", { name: "Older version" }));
  await user.click(await screen.findByRole("option", { name: /0a9b8c7/ }));

  await waitFor(() => expect(router.state.location.search).toEqual({ source: "ledger", from: "s1", to: "s3" }));
  expect(router.state.location.pathname).toBe("/projects/p1/diff");
});

test("fewer than two saved versions show an empty state", async () => {
  server.use(http.get("/api/v1/projects/:id/spec/snapshots", () => HttpResponse.json([SNAPSHOTS[0]])));
  renderRoute("/projects/p1/diff");

  expect(await screen.findByRole("heading", { name: "Nothing to compare yet" })).toBeInTheDocument();
  expect(screen.getByText("A comparison needs two saved versions of the spec. Each save adds one.")).toBeInTheDocument();
});

test("a non-default source's empty state says each new version adds one", async () => {
  server.use(...multiSpecHandlers(), http.get("/api/v1/projects/:id/spec/snapshots", () => HttpResponse.json([SNAPSHOTS[0]])));
  renderRoute("/projects/p1/diff?source=ledger");

  expect(await screen.findByRole("heading", { name: "Nothing to compare yet" })).toBeInTheDocument();
  expect(screen.getByText("A comparison needs two saved versions of the spec. Each new version adds one.")).toBeInTheDocument();
});
