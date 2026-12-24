import { screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { afterEach, beforeAll, beforeEach, expect, it, vi } from "vitest";
import type { components } from "@/lib/api/generated/schema";
import { analyticsHandler, analyticsReport } from "@/test/msw/handlers/analytics";
import { defaultMe } from "@/test/msw/handlers/me";
import { server } from "@/test/msw/server";
import { renderRoute, stubViewport } from "@/test/renderRoute";
import { analyticsQuery } from "./api";
import { rangeDates } from "./range";

type ProjectSummary = components["schemas"]["ProjectSummary"];
type AnalyticsDay = components["schemas"]["AnalyticsDay"];
type AnalyticsResponse = components["schemas"]["AnalyticsResponse"];

const ANALYTICS_PATH = "/api/v1/orgs/:orgId/analytics";
const PROJECTS_PATH = "/api/v1/orgs/:orgId/projects";
const SERVER_ERROR = { type: "about:blank", title: "Server error", status: 500, code: "INTERNAL" };
const CHART_TITLES = [
  "Runs per day",
  "Success rate",
  "Run duration",
  "Duration per step",
  "Top failure codes",
  "Breaking changes",
  "Versions released",
];

// The analytics page loads recharts lazily. Warm that import here, so the first test does not wait on it.
beforeAll(async () => {
  await import("@/features/analytics");
}, 30_000);

// jsdom has no layout: every chart gets a fixed size instead of waiting for ResponsiveContainer.
vi.mock("recharts", async (importOriginal) => {
  const { withFixedSizeCharts } = await import("@/test/fixedSizeRecharts");
  return withFixedSizeCharts(await importOriginal<typeof import("recharts")>());
});

/** Dec 1 to Dec 7, 2026, with the default counts from the MSW builder. */
const WEEK = (overrides?: Partial<AnalyticsResponse>) => analyticsReport("2026-12-01", "2026-12-07", overrides);

/** The day values of a day that had no runs. */
const NO_RUNS: Partial<AnalyticsDay> = {
  runs: 0,
  statusCounts: {},
  successRate: null,
  p50Ms: null,
  p95Ms: null,
  stepP95Ms: {},
  breakingCount: 0,
  versionsReleased: 0,
};

/** The report with every day replaced by `change(day, index)`. */
function mapDays(report: AnalyticsResponse, change: (day: AnalyticsDay, index: number) => Partial<AnalyticsDay>): AnalyticsResponse {
  return { ...report, days: report.days.map((day, index) => ({ ...day, ...change(day, index) })) };
}

/** Serves one fixed report for every analytics request. */
function serveReport(report: AnalyticsResponse) {
  server.use(http.get(ANALYTICS_PATH, () => HttpResponse.json(report)));
}

/** The card whose heading is `title`. */
function cardOf(title: string): HTMLElement {
  const card = screen.getByRole("heading", { name: title }).closest("section");
  if (!card) throw new Error(`no card titled ${title}`);
  return card;
}

/** Opens the table view of the card titled `title`, once the report has loaded. */
async function showTable(title: string) {
  await screen.findAllByRole("button", { name: "Show as table" });
  await userEvent.click(within(cardOf(title)).getByRole("button", { name: "Show as table" }));
}

/** The text of each legend entry in the card titled `title`, in drawn order. */
function legendTexts(title: string) {
  return Array.from(cardOf(title).querySelectorAll(".recharts-legend-item-text")).map((item) => item.textContent);
}

/** The text of each data cell in the row whose label is `day`. */
function rowTexts(table: HTMLElement, day: string) {
  const row = within(table).getByRole("rowheader", { name: day }).closest("tr");
  if (!row) throw new Error(`no row labelled ${day}`);
  return within(row).getAllByRole("cell").map((cell) => cell.textContent);
}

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

  await waitFor(() => expect(screen.getByRole("radio", { name: "90 days" })).toBeChecked());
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

  expect(await screen.findByRole("status")).toHaveTextContent("Couldn't load projects.");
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

it("every chart shows a skeleton with its title while the report loads", async () => {
  server.use(http.get(ANALYTICS_PATH, () => new Promise<Response>(() => {})));
  renderRoute("/orgs/org1/analytics");

  expect(await screen.findAllByTestId("chart-skeleton")).toHaveLength(7);
  for (const title of CHART_TITLES) expect(screen.getByRole("heading", { name: title })).toBeInTheDocument();
});

it("a 500 on the report shows an error with retry in every chart card, and Retry loads the charts", async () => {
  const user = userEvent.setup();
  let failing = true;
  server.use(
    http.get(ANALYTICS_PATH, () =>
      failing ? HttpResponse.json(SERVER_ERROR, { status: 500 }) : HttpResponse.json(WEEK()),
    ),
  );
  renderRoute("/orgs/org1/analytics");

  const retry = await screen.findAllByRole("button", { name: "Retry" });
  expect(retry).toHaveLength(7);
  for (const title of CHART_TITLES) expect(screen.getByRole("heading", { name: title })).toBeInTheDocument();

  failing = false;
  const before = analyticsRequests.length;
  await user.click(retry[0] as HTMLElement);

  await waitFor(() => expect(analyticsRequests.length).toBeGreaterThan(before));
  await waitFor(() => {
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
    expect(screen.getAllByRole("button", { name: "Show as table" })).toHaveLength(7);
  });
});

it("a failed background refetch keeps the charts on screen", async () => {
  let failing = false;
  server.use(
    http.get(ANALYTICS_PATH, () => (failing ? HttpResponse.json(SERVER_ERROR, { status: 500 }) : HttpResponse.json(WEEK()))),
  );
  const router = renderRoute("/orgs/org1/analytics?range=7");
  await screen.findAllByRole("button", { name: "Show as table" });

  failing = true;
  const { queryClient } = router.options.context;
  await queryClient.invalidateQueries({ queryKey: ["orgs", "org1", "analytics"] });

  const { queryKey } = analyticsQuery("org1", rangeDates(7, new Date()));
  await waitFor(() => expect(queryClient.getQueryState(queryKey)?.status).toBe("error"));
  expect(screen.getAllByRole("button", { name: "Show as table" })).toHaveLength(7);
  expect(screen.queryByRole("alert")).not.toBeInTheDocument();
});

it("renders seven chart cards with their titles", async () => {
  renderRoute("/orgs/org1/analytics");

  for (const title of CHART_TITLES) {
    expect(await screen.findByRole("heading", { name: title })).toBeInTheDocument();
  }
  expect(await screen.findAllByRole("button", { name: "Show as table" })).toHaveLength(7);
});

it("shows the empty state when the range has no runs", async () => {
  serveReport({ ...mapDays(WEEK(), () => NO_RUNS), topFailureCodes: [] });
  renderRoute("/orgs/org1/analytics");

  expect(await screen.findAllByText("No runs in this range.")).toHaveLength(7); // every card, including top failure codes
  expect(screen.queryByRole("button", { name: "Show as table" })).not.toBeInTheDocument();
});

it("success rate table shows a dash for days without runs", async () => {
  serveReport(mapDays(WEEK(), (_, index) => (index === 2 ? NO_RUNS : {})));
  renderRoute("/orgs/org1/analytics");

  await showTable("Success rate");

  expect(screen.getByRole("cell", { name: "–" })).toBeInTheDocument();
});

it("failure codes card is empty when runs exist but none failed", async () => {
  serveReport(WEEK({ topFailureCodes: [] }));
  renderRoute("/orgs/org1/analytics");

  expect(await screen.findByText("No failures in this range.")).toBeInTheDocument();
  expect(screen.queryByText("No runs in this range.")).not.toBeInTheDocument();
  await waitFor(() => expect(screen.getAllByRole("button", { name: "Show as table" })).toHaveLength(6));
});

it("runs per day table has one row per day in the range", async () => {
  renderRoute("/orgs/org1/analytics?range=7");

  await showTable("Runs per day");

  expect(within(screen.getByRole("table", { name: "Runs per day, by status" })).getAllByRole("row")).toHaveLength(8);
});

it("status table has a column per status present, with the counts from the data", async () => {
  serveReport(WEEK());
  renderRoute("/orgs/org1/analytics");

  await showTable("Runs per day");

  const table = screen.getByRole("table", { name: "Runs per day, by status" });
  expect(within(table).getAllByRole("columnheader").map((header) => header.textContent)).toEqual(["Day", "Succeeded", "Failed"]);
  // Dec 1 has 3 runs, one of them failed.
  expect(rowTexts(table, "Dec 1")).toEqual(["2", "1"]);
});

it("run duration table shows p50 and p95 in seconds", async () => {
  serveReport(WEEK());
  renderRoute("/orgs/org1/analytics");

  await showTable("Run duration");

  // Dec 1: p50 40 000 ms and p95 90 000 ms.
  expect(rowTexts(screen.getByRole("table", { name: "Run duration by day" }), "Dec 1")).toEqual(["40.0 s", "90.0 s"]);
});

it("duration per step lists known steps in StepName order, unknown keys last, and a missing step as a dash", async () => {
  const STEP_DAYS: Array<Record<string, number>> = [
    { LINT_SPEC: 800, RUN_GENERATORS: 30_000, NEW_STEP: 5_000 },
    { RUN_GENERATORS: 31_000 },
  ];
  serveReport(mapDays(WEEK(), (_, index) => ({ stepP95Ms: STEP_DAYS[index] ?? { LINT_SPEC: 800, RUN_GENERATORS: 30_000 } })));
  renderRoute("/orgs/org1/analytics");

  await showTable("Duration per step");

  const table = screen.getByRole("table", { name: "Duration per step by day" });
  expect(within(table).getAllByRole("columnheader").map((header) => header.textContent)).toEqual([
    "Day",
    "Lint spec",
    "Run generators",
    "NEW_STEP",
  ]);
  expect(rowTexts(table, "Dec 1")).toEqual(["0.8 s", "30.0 s", "5.0 s"]);
  expect(rowTexts(table, "Dec 2")).toEqual(["–", "31.0 s", "–"]);
});

it("top failure codes table has Code and Count columns", async () => {
  serveReport(WEEK({ topFailureCodes: [{ code: "SPEC_INVALID", count: 2 }] }));
  renderRoute("/orgs/org1/analytics");

  await showTable("Top failure codes");

  const table = screen.getByRole("table", { name: "Top failure codes" });
  expect(within(table).getAllByRole("columnheader").map((header) => header.textContent)).toEqual(["Code", "Count"]);
  expect(rowTexts(table, "SPEC_INVALID")).toEqual(["2"]);
});

it("success rate table shows the percentage of finished runs", async () => {
  serveReport(WEEK());
  renderRoute("/orgs/org1/analytics");

  await showTable("Success rate");

  // Dec 1: 3 runs, one failed, so 2 of 3 succeeded.
  expect(rowTexts(screen.getByRole("table", { name: "Success rate by day" }), "Dec 1")).toEqual(["66.7%"]);
});

it("success rate line breaks at a day with no rate", async () => {
  serveReport(mapDays(WEEK(), (_, index) => (index === 2 ? { successRate: null } : {})));
  renderRoute("/orgs/org1/analytics");
  await screen.findAllByRole("button", { name: "Show as table" });

  // A line draws one path segment per run of days with a rate. The null day splits it into two.
  const line = cardOf("Success rate").querySelector(".recharts-line-curve");
  expect(line?.getAttribute("d")?.match(/M/g)).toHaveLength(2);
});

it("breaking changes and versions released tables show their own counts", async () => {
  serveReport(mapDays(WEEK(), (_, index) => (index === 2 ? { breakingCount: 2, versionsReleased: 5 } : {})));
  renderRoute("/orgs/org1/analytics");

  await showTable("Breaking changes");
  expect(rowTexts(screen.getByRole("table", { name: "Breaking changes by day" }), "Dec 3")).toEqual(["2"]);
  await showTable("Versions released");
  expect(rowTexts(screen.getByRole("table", { name: "Versions released by day" }), "Dec 3")).toEqual(["5"]);
});

it("runs chart draws one bar per status, in legend order", async () => {
  serveReport(WEEK());
  renderRoute("/orgs/org1/analytics");
  await screen.findAllByRole("button", { name: "Show as table" });

  const card = cardOf("Runs per day");
  const bars = Array.from(card.querySelectorAll(".recharts-bar"));
  expect(bars).toHaveLength(2);
  // Each bar draws its own rectangles: the first is Succeeded, the second Failed.
  expect(bars.map((bar) => bar.querySelectorAll(".recharts-bar-rectangle").length > 0)).toEqual([true, true]);
  expect(legendTexts("Runs per day")).toEqual(["Succeeded", "Failed"]);
});

it("a status that appears after the first render is listed in pipeline order", async () => {
  serveReport(WEEK());
  const router = renderRoute("/orgs/org1/analytics");
  await screen.findAllByRole("button", { name: "Show as table" });
  expect(legendTexts("Runs per day")).toEqual(["Succeeded", "Failed"]);

  serveReport(mapDays(WEEK(), (day, index) => ({ statusCounts: { ...day.statusCounts, QUEUED: index === 0 ? 1 : 0 } })));
  await router.options.context.queryClient.invalidateQueries({ queryKey: ["orgs", "org1", "analytics"] });

  await waitFor(() => expect(legendTexts("Runs per day")).toEqual(["Queued", "Succeeded", "Failed"]));
});

it("success rate says no finished runs when no day has a rate", async () => {
  serveReport(mapDays(WEEK(), () => ({ successRate: null })));
  renderRoute("/orgs/org1/analytics");

  const message = await screen.findByText("No finished runs in this range.");
  expect(cardOf("Success rate")).toContainElement(message);
  expect(within(cardOf("Success rate")).queryByRole("button", { name: "Show as table" })).not.toBeInTheDocument();
});

it("run duration says no finished runs when no day has a timing", async () => {
  serveReport(mapDays(WEEK(), () => ({ p50Ms: null, p95Ms: null })));
  renderRoute("/orgs/org1/analytics");

  const message = await screen.findByText("No finished runs in this range.");
  expect(cardOf("Run duration")).toContainElement(message);
});

it("duration per step says no step timings when no day has a step", async () => {
  serveReport(mapDays(WEEK(), () => ({ stepP95Ms: {} })));
  renderRoute("/orgs/org1/analytics");

  const message = await screen.findByText("No step timings in this range.");
  expect(cardOf("Duration per step")).toContainElement(message);
});
