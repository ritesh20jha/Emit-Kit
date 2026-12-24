import { screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { afterEach, beforeEach, expect, it } from "vitest";
import type { components } from "@/lib/api/generated/schema";
import { analyticsHandler, analyticsReport } from "@/test/msw/handlers/analytics";
import { defaultMe } from "@/test/msw/handlers/me";
import { server } from "@/test/msw/server";
import { renderRoute, stubViewport } from "@/test/renderRoute";
import { rangeDates } from "./range";

type ProjectSummary = components["schemas"]["ProjectSummary"];

const ANALYTICS_PATH = "/api/v1/orgs/:orgId/analytics";
const PROJECTS_PATH = "/api/v1/orgs/:orgId/projects";
const SERVER_ERROR = { type: "about:blank", title: "Server error", status: 500, code: "INTERNAL" };

const billing: ProjectSummary = { id: "01JPROJ0", repoFullName: "acme-billing", currentVersion: null, lastRunAt: null, lastRunStatus: null };
const petstore: ProjectSummary = { id: "01JPROJ1", repoFullName: "acme-petstore", currentVersion: null, lastRunAt: null, lastRunStatus: null };

// jsdom lacks the pointer-capture and scroll APIs that Radix Select calls when it opens.
Element.prototype.hasPointerCapture = () => false;
Element.prototype.releasePointerCapture = () => {};
Element.prototype.scrollIntoView = () => {};

/** The query string of every analytics request, oldest first. */
const analyticsRequests: URLSearchParams[] = [];
/** The query string of every project list request, oldest first. */
const projectRequests: URLSearchParams[] = [];
const lastAnalytics = () => {
  const last = analyticsRequests.at(-1);
  if (last === undefined) throw new Error("no analytics request yet");
  return last;
};

/** Two pages of projects. acme-petstore is only on the second, so offering it proves the list follows nextCursor. */
const projectsHandler = http.get(PROJECTS_PATH, ({ request }) => {
  const params = new URL(request.url).searchParams;
  projectRequests.push(params);
  return HttpResponse.json(
    params.get("cursor") === "page2" ? { items: [petstore], nextCursor: null } : { items: [billing], nextCursor: "page2" },
  );
});

beforeEach(() => {
  stubViewport();
  server.use(
    http.get("/api/v1/me", () => HttpResponse.json({ ...defaultMe, features: ["ANALYTICS"] })),
    analyticsHandler,
    projectsHandler,
  );
  server.events.on("request:start", ({ request }) => {
    const url = new URL(request.url);
    if (url.pathname.endsWith("/analytics")) analyticsRequests.push(url.searchParams);
  });
});

afterEach(() => {
  server.events.removeAllListeners();
  analyticsRequests.length = 0;
  projectRequests.length = 0;
});

it("choosing 90 days writes range=90 to the URL", async () => {
  const user = userEvent.setup();
  const router = renderRoute("/orgs/org1/analytics");

  await user.click(await screen.findByRole("radio", { name: "90 days" }));

  expect(screen.getByRole("radio", { name: "90 days" })).toBeChecked();
  await waitFor(() => expect(router.state.location.search).toMatchObject({ range: 90 }));
});

it("changing the range refetches with the new from date", async () => {
  const user = userEvent.setup();
  renderRoute("/orgs/org1/analytics");
  await waitFor(() => expect(analyticsRequests).toHaveLength(1));

  await user.click(await screen.findByRole("radio", { name: "90 days" }));

  await waitFor(() => expect(lastAnalytics().get("from")).toBe(rangeDates(90, new Date()).from));
  expect(lastAnalytics().get("to")).toBe(rangeDates(90, new Date()).to);
});

it("project filter sends projectId and writes it to the URL", async () => {
  const user = userEvent.setup();
  const router = renderRoute("/orgs/org1/analytics");

  await user.click(await screen.findByRole("combobox", { name: "Project" }));
  await user.click(await screen.findByRole("option", { name: "acme-petstore" }));

  await waitFor(() => expect(router.state.location.search).toMatchObject({ projectId: "01JPROJ1" }));
  await waitFor(() => expect(lastAnalytics().get("projectId")).toBe("01JPROJ1"));
});

it("all projects omits projectId from the request and the URL", async () => {
  const user = userEvent.setup();
  const router = renderRoute("/orgs/org1/analytics?projectId=01JPROJ1");
  const trigger = await screen.findByRole("combobox", { name: "Project" });
  await waitFor(() => expect(trigger).toHaveTextContent("acme-petstore"));
  expect(lastAnalytics().get("projectId")).toBe("01JPROJ1");

  await user.click(trigger);
  await user.click(await screen.findByRole("option", { name: "All projects" }));

  await waitFor(() => expect(lastAnalytics().has("projectId")).toBe(false));
  expect(router.state.location.search).not.toHaveProperty("projectId");
  expect(trigger).toHaveTextContent("All projects");
});

it("offers a project from the second page of the list", async () => {
  const user = userEvent.setup();
  renderRoute("/orgs/org1/analytics");

  await user.click(await screen.findByRole("combobox", { name: "Project" }));

  expect(await screen.findByRole("option", { name: "acme-petstore" })).toBeInTheDocument();
  expect(projectRequests.map((params) => params.get("cursor"))).toEqual([null, "page2"]);
  expect(projectRequests[0]?.get("limit")).toBe("100");
});

it("a failed project list shows a retry, and Retry loading projects recovers the picker", async () => {
  const user = userEvent.setup();
  let failing = true;
  server.use(
    http.get(PROJECTS_PATH, () =>
      failing ? HttpResponse.json(SERVER_ERROR, { status: 500 }) : HttpResponse.json({ items: [petstore], nextCursor: null }),
    ),
  );
  const router = renderRoute("/orgs/org1/analytics?projectId=01JPROJ1");

  expect(await screen.findByText("Couldn't load projects.")).toBeInTheDocument();
  expect(screen.getByRole("radio", { name: "30 days" })).toBeChecked();
  expect(screen.getByRole("combobox", { name: "Project" })).toHaveTextContent("Unknown project");

  failing = false;
  await user.click(screen.getByRole("button", { name: "Retry loading projects" }));

  await waitFor(() => expect(screen.queryByText("Couldn't load projects.")).not.toBeInTheDocument());
  await user.click(screen.getByRole("combobox", { name: "Project" }));
  expect(await screen.findByRole("option", { name: "acme-petstore" })).toBeInTheDocument();
  await user.click(screen.getByRole("option", { name: "All projects" }));
  await waitFor(() => expect(router.state.location.search).not.toHaveProperty("projectId"));
});

it("a projectId the list does not contain shows Unknown project", async () => {
  renderRoute("/orgs/org1/analytics?projectId=01JGONE");

  const trigger = await screen.findByRole("combobox", { name: "Project" });
  await waitFor(() => expect(trigger).toHaveTextContent("Unknown project"));
});

it("shows Loading projects while the list has not arrived", async () => {
  server.use(http.get(PROJECTS_PATH, () => new Promise<Response>(() => {})));
  renderRoute("/orgs/org1/analytics?projectId=01JPROJ1");

  expect(await screen.findByRole("combobox", { name: "Project" })).toHaveTextContent("Loading projects…");
});

it("a range change keeps the project in the URL", async () => {
  const user = userEvent.setup();
  const router = renderRoute("/orgs/org1/analytics?projectId=01JPROJ1");

  await user.click(await screen.findByRole("radio", { name: "7 days" }));

  await waitFor(() => expect(router.state.location.search).toMatchObject({ range: 7, projectId: "01JPROJ1" }));
});

it("picking a project keeps the range in the URL", async () => {
  const user = userEvent.setup();
  const router = renderRoute("/orgs/org1/analytics?range=7");

  await user.click(await screen.findByRole("combobox", { name: "Project" }));
  await user.click(await screen.findByRole("option", { name: "acme-petstore" }));

  await waitFor(() => expect(router.state.location.search).toMatchObject({ range: 7, projectId: "01JPROJ1" }));
  await waitFor(() => expect(lastAnalytics().get("from")).toBe(rangeDates(7, new Date()).from));
});

it("a non-member sends no analytics request", async () => {
  renderRoute("/orgs/org2/analytics");

  expect(await screen.findByText("You need admin access to view analytics. Ask an org admin.")).toBeInTheDocument();
  expect(analyticsRequests).toHaveLength(0);
});

it("shows a loading status while the report loads", async () => {
  server.use(http.get(ANALYTICS_PATH, () => new Promise<Response>(() => {})));
  renderRoute("/orgs/org1/analytics");

  expect(await screen.findByRole("status", { name: "Loading analytics" })).toBeInTheDocument();
});

it("a failed report shows ErrorState, and Retry sends another request until the report loads", async () => {
  const user = userEvent.setup();
  let failing = true;
  server.use(
    http.get(ANALYTICS_PATH, () =>
      failing ? HttpResponse.json(SERVER_ERROR, { status: 500 }) : HttpResponse.json(analyticsReport("2026-12-01", "2026-12-07")),
    ),
  );
  renderRoute("/orgs/org1/analytics");

  const retry = await screen.findByRole("button", { name: "Retry" });
  failing = false;
  const before = analyticsRequests.length;
  await user.click(retry);

  await waitFor(() => expect(analyticsRequests.length).toBeGreaterThan(before));
  await waitFor(() => {
    expect(screen.queryByRole("status", { name: "Loading analytics" })).not.toBeInTheDocument();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
  });
});
