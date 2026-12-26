import { screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { afterEach, beforeEach, expect, test } from "vitest";
import { projectHandlers, run, runDetail } from "@/test/msw/handlers/projects";
import { multiSpecHandlers, urlSource } from "@/test/msw/handlers/spec-sources";
import { server } from "@/test/msw/server";
import { renderRoute, stubViewport } from "@/test/renderRoute";

beforeEach(() => {
  stubViewport();
  server.use(...projectHandlers);
});

afterEach(() => {
  server.events.removeAllListeners();
});

test("overview shows last run, version, spec, health and recent runs", async () => {
  renderRoute("/projects/p1");

  const lastRun = await screen.findByRole("region", { name: "Last run" });
  expect(await within(lastRun).findByText("Succeeded")).toBeInTheDocument();
  expect(within(lastRun).getByText("Manual")).toBeInTheDocument();
  expect(within(lastRun).getByRole("link", { name: "View run" })).toHaveAttribute("href", "/runs/r1");

  const version = screen.getByRole("region", { name: "Version" });
  expect(await within(version).findByText("1.4.0")).toBeInTheDocument();
  expect(within(version).getByText("Minor")).toBeInTheDocument();
  expect(within(version).getByRole("link", { name: "Pull request #18" })).toHaveAttribute(
    "href",
    "https://github.com/acme/billing-api/pull/18",
  );

  const spec = screen.getByRole("region", { name: "Spec" });
  expect(within(spec).getByText("openapi/billing.yaml")).toBeInTheDocument();
  expect(within(spec).getByText("main")).toBeInTheDocument();
  expect(await within(spec).findByText("1 error · 2 warnings · 0 info")).toBeInTheDocument();

  const health = screen.getByRole("region", { name: "Health" });
  expect(within(health).getByText("Webhook registered")).toBeInTheDocument();
  expect(await within(health).findByText("GitHub quota: 4800 of 5000 left")).toBeInTheDocument();
  expect(await within(health).findByText("AI key set")).toBeInTheDocument();

  const recent = screen.getByRole("region", { name: "Recent activity" });
  const links = await within(recent).findAllByRole("link");
  expect(links.map((link) => link.getAttribute("href"))).toEqual(["/runs/r1", "/runs/r2", "/runs/r3", "/runs/r4", "/runs/r5"]);
});

test("spec shows no lint counts until the lint step has finished", async () => {
  server.use(
    http.get("/api/v1/runs/:runId", ({ params }) => {
      const detail = runDetail(run(String(params.runId), "RUNNING", "MANUAL", 0, null));
      // Lint has not run yet, so the backend's zero counts mean nothing.
      return HttpResponse.json({ ...detail, steps: [{ name: "LINT_SPEC", status: "PENDING", durationMs: null }] });
    }),
  );
  renderRoute("/projects/p1");

  const spec = await screen.findByRole("region", { name: "Spec" });
  expect(await within(spec).findByText("Not linted yet")).toBeInTheDocument();
  expect(within(spec).queryByText(/ · /)).not.toBeInTheDocument();
});

test("trigger run posts and navigates to the run", async () => {
  const user = userEvent.setup();
  let body: unknown;
  server.use(
    http.post("/api/v1/projects/:id/runs", async ({ request }) => {
      body = await request.json();
      return HttpResponse.json(runDetail(run("r9", "QUEUED", "MANUAL", 0, null)), { status: 201 });
    }),
  );
  const router = renderRoute("/projects/p1");

  await user.click(await screen.findByRole("button", { name: "Trigger run" }));

  await waitFor(() => expect(router.state.location.pathname).toBe("/runs/r9"));
  expect(body).toEqual({ dryRun: false });
});

test("a viewer sees the last run but no Trigger run or Rerun", async () => {
  renderRoute("/projects/p1", "VIEWER");

  const lastRun = await screen.findByRole("region", { name: "Last run" });
  expect(await within(lastRun).findByText("Succeeded")).toBeInTheDocument();
  expect(within(lastRun).getByRole("link", { name: "View run" })).toBeInTheDocument();
  expect(screen.queryByRole("button", { name: "Trigger run" })).not.toBeInTheDocument();
  expect(screen.queryByRole("button", { name: "Rerun" })).not.toBeInTheDocument();
});

test("tabs are links with aria-current", async () => {
  renderRoute("/projects/p1");

  const tabs = await screen.findByRole("navigation", { name: "Sections" });
  expect(within(tabs).getAllByRole("link").map((link) => link.textContent)).toEqual([
    "Overview",
    "Runs",
    "Editor",
    "Diff",
    "Config",
    "Versions",
    "Settings",
  ]);
  expect(within(tabs).getByRole("link", { name: "Overview" })).toHaveAttribute("href", "/projects/p1");
  expect(within(tabs).getByRole("link", { name: "Overview" })).toHaveAttribute("aria-current", "page");
  expect(within(tabs).getByRole("link", { name: "Versions" })).toHaveAttribute("href", "/projects/p1/versions");
  expect(within(tabs).getByRole("link", { name: "Versions" })).not.toHaveAttribute("aria-current");
});

test("on ?source=ledger the runs, versions and Trigger run carry the ledger's id", async () => {
  const user = userEvent.setup();
  const requested: URL[] = [];
  server.events.on("request:start", ({ request }) => {
    if (request.method === "GET") requested.push(new URL(request.url));
  });
  let body: unknown;
  server.use(
    ...multiSpecHandlers(),
    http.post("/api/v1/projects/:id/runs", async ({ request }) => {
      body = await request.json();
      return HttpResponse.json(runDetail(run("r8", "QUEUED", "MANUAL", 0, null)), { status: 201 });
    }),
  );
  const router = renderRoute("/projects/p1?source=ledger");

  const lastRun = await screen.findByRole("region", { name: "Last run" });
  await user.click(await within(lastRun).findByRole("button", { name: "Trigger run" }));

  await waitFor(() => expect(router.state.location.pathname).toBe("/runs/r8"));
  expect(body).toEqual({ dryRun: false, specSourceId: "src-ledger" });
  for (const endpoint of ["/api/v1/projects/p1/runs", "/api/v1/projects/p1/versions"]) {
    const sources = requested.filter((url) => url.pathname === endpoint).map((url) => url.searchParams.get("specSource"));
    expect(sources.length).toBeGreaterThan(0);
    expect(new Set(sources)).toEqual(new Set(["src-ledger"]));
  }
});

test("a URL source shows its URL in place of the path and branch", async () => {
  server.use(...multiSpecHandlers());
  renderRoute("/projects/p1?source=billing");

  const spec = await screen.findByRole("region", { name: "Spec" });
  expect(within(spec).getByText(urlSource.url ?? "")).toBeInTheDocument();
  expect(within(spec).queryByText("Path")).not.toBeInTheDocument();
  expect(within(spec).queryByText("Branch")).not.toBeInTheDocument();
});
