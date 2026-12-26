import { screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import type { FeatureFlag } from "@/lib/features";
import type { components } from "@/lib/api/generated/schema";
import { auditEvents, auditHandlers, auditPage } from "@/test/msw/handlers/audit";
import { defaultMe } from "@/test/msw/handlers/me";
import { server } from "@/test/msw/server";
import { renderRoute } from "@/test/renderRoute";
import { parseAuditSearch } from "./schemas";

type Role = components["schemas"]["Role"];
type MeResponse = components["schemas"]["MeResponse"];

const AUDIT_PATH = "/api/v1/orgs/:orgId/audit";
const ME_PATH = "/api/v1/me";
const NOT_AVAILABLE = "The audit log is not available for this organization.";
const NO_ACCESS = "You need admin access to view the audit log. Ask an org admin.";
const ORG_SCOPED_FAILURE = { type: "about:blank", title: "Server error", status: 500, code: "INTERNAL" };

/** Every audit request the page sends, so a test can check what went over the wire. */
let auditCalls: URLSearchParams[] = [];

/** jsdom has no matchMedia. Responsive tables read min-width, so the stub answers both kinds. */
function stubViewport(width: number) {
  window.matchMedia = ((query: string) => {
    const max = /max-width:\s*(\d+)px/.exec(query);
    const min = /min-width:\s*(\d+)px/.exec(query);
    const matches = max ? width <= Number(max[1]) : min ? width >= Number(min[1]) : false;
    return { matches, media: query, addEventListener: () => {}, removeEventListener: () => {} };
  }) as unknown as typeof window.matchMedia;
}

/** The table row that holds `text`. */
function rowWith(table: HTMLElement, text: string): HTMLElement {
  const row = within(table).getByText(text).closest("tr");
  if (row === null) throw new Error(`no table row holds ${text}`);
  return row;
}

/** The signed-in user, in org1 with `role` and the `features` on. */
function me(role: Role = "ADMIN", features: FeatureFlag[] = ["AUDIT_LOG"]): MeResponse {
  return { ...defaultMe, orgs: [{ orgId: "org1", name: "Acme", slug: "acme", isPersonal: false, role }], features };
}

/** Signs the user in for every /me request, the org-scoped flag request included. */
function signedIn(role: Role = "ADMIN", features: FeatureFlag[] = ["AUDIT_LOG"]) {
  server.use(http.get(ME_PATH, () => HttpResponse.json(me(role, features))));
}

beforeEach(() => {
  stubViewport(1280);
  auditCalls = [];
  server.use(...auditHandlers);
  server.events.on("request:start", ({ request }) => {
    const url = new URL(request.url);
    if (url.pathname.endsWith("/audit")) auditCalls.push(url.searchParams);
  });
});

afterEach(() => {
  server.events.removeAllListeners();
});

describe("audit log page", () => {
  it("loading shows skeleton rows", async () => {
    signedIn();
    server.use(http.get(AUDIT_PATH, () => new Promise<never>(() => {})));
    renderRoute("/orgs/org1/audit");

    const loading = await screen.findByText("Loading audit events…");
    expect(loading.parentElement).toHaveAttribute("aria-busy", "true");
    expect(loading.parentElement?.querySelectorAll('[class*="animate-pulse"]')).toHaveLength(3);
  });

  it("error shows ErrorState with retry that refetches", async () => {
    const user = userEvent.setup();
    signedIn();
    let calls = 0;
    server.use(
      http.get(AUDIT_PATH, () => {
        calls += 1;
        return HttpResponse.json({ type: "about:blank", title: "Storage", status: 500, code: "STORAGE_ERROR" }, { status: 500 });
      }),
    );
    renderRoute("/orgs/org1/audit");

    expect(await screen.findByRole("alert")).toHaveTextContent("STORAGE_ERROR");
    server.use(http.get(AUDIT_PATH, () => HttpResponse.json(auditPage)));
    await user.click(screen.getByRole("button", { name: "Retry" }));

    expect(await screen.findByText("project.create")).toBeInTheDocument();
    expect(calls).toBe(1);
  });

  it("empty result shows EmptyState 'No audit events match these filters'", async () => {
    signedIn();
    server.use(http.get(AUDIT_PATH, () => HttpResponse.json({ items: [], nextCursor: null })));
    renderRoute("/orgs/org1/audit?action=run.approve");

    expect(await screen.findByRole("heading", { name: "No audit events match these filters" })).toBeInTheDocument();
  });

  it("data shows one row per event with actor, action and target", async () => {
    signedIn();
    renderRoute("/orgs/org1/audit");

    const table = await screen.findByRole("table", { name: "Audit events" });
    expect(within(table).getAllByRole("row")).toHaveLength(auditEvents.length + 1);
    const first = rowWith(table, "project.create");
    expect(within(first).getByText("USER")).toBeInTheDocument();
    expect(within(first).getByText("u1")).toBeInTheDocument();
    expect(within(first).getByText("project p1")).toBeInTheDocument();
    expect(within(rowWith(table, "run.trigger")).getByText("SYSTEM")).toBeInTheDocument();
    expect(within(rowWith(table, "token.create")).getByText("TOKEN")).toBeInTheDocument();
  });

  it("403 from the API shows NoAccessState", async () => {
    signedIn();
    server.use(http.get(AUDIT_PATH, () => HttpResponse.json({ type: "about:blank", title: "Forbidden", status: 403, code: "FORBIDDEN" }, { status: 403 })));
    renderRoute("/orgs/org1/audit");

    expect(await screen.findByText(NO_ACCESS)).toBeInTheDocument();
  });

  it("viewer sees NoAccessState and no audit request is sent", async () => {
    signedIn("VIEWER");
    renderRoute("/orgs/org1/audit");

    expect(await screen.findByText(NO_ACCESS)).toBeInTheDocument();
    expect(auditCalls).toHaveLength(0);
  });

  it("flag pending shows the skeleton and sends no audit request", async () => {
    server.use(
      http.get(ME_PATH, ({ request }) =>
        new URL(request.url).searchParams.has("orgId") ? new Promise<never>(() => {}) : HttpResponse.json(me()),
      ),
    );
    renderRoute("/orgs/org1/audit");

    expect(await screen.findByText("Loading audit events…")).toBeInTheDocument();
    expect(auditCalls).toHaveLength(0);
  });

  it("flag off shows 'The audit log is not available for this organization.' and sends no audit request", async () => {
    signedIn("ADMIN", []);
    renderRoute("/orgs/org1/audit");

    expect(await screen.findByText(NOT_AVAILABLE)).toBeInTheDocument();
    expect(auditCalls).toHaveLength(0);
  });

  it("a failed flag request shows ErrorState, and Retry refetches the flag", async () => {
    const user = userEvent.setup();
    let flagCalls = 0;
    server.use(
      http.get(ME_PATH, ({ request }) => {
        if (!new URL(request.url).searchParams.has("orgId")) return HttpResponse.json(me());
        flagCalls += 1;
        return flagCalls === 1 ? HttpResponse.json(ORG_SCOPED_FAILURE, { status: 500 }) : HttpResponse.json(me());
      }),
    );
    renderRoute("/orgs/org1/audit");

    expect(await screen.findByRole("alert")).toHaveTextContent("INTERNAL");
    expect(screen.queryByText(NOT_AVAILABLE)).not.toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Retry" }));

    expect(await screen.findByRole("table", { name: "Audit events" })).toBeInTheDocument();
    expect(flagCalls).toBe(2);
    expect(auditCalls).toHaveLength(1);
  });

  it("created time is shown in local time with the UTC instant in the title", async () => {
    signedIn();
    renderRoute("/orgs/org1/audit");

    const time = await screen.findByTitle("2026-12-20T09:15:00Z");
    expect(time.tagName).toBe("TIME");
    expect(time).toHaveAttribute("datetime", "2026-12-20T09:15:00Z");
    expect(time).toHaveTextContent(new Date("2026-12-20T09:15:00Z").toLocaleString());
  });

  it("an event with no actor id or target reads as its type and a dash, never 'null'", async () => {
    signedIn();
    renderRoute("/orgs/org1/audit");

    const table = await screen.findByRole("table", { name: "Audit events" });
    const system = rowWith(table, "run.trigger");
    expect(within(system).getByText("SYSTEM")).toBeInTheDocument();
    expect(within(system).getByText("—")).toBeInTheDocument();
    expect(within(table).queryByText("null")).not.toBeInTheDocument();
  });

  it("empty metadata shows a dash, and other metadata is collapsed JSON", async () => {
    signedIn();
    renderRoute("/orgs/org1/audit");

    const table = await screen.findByRole("table", { name: "Audit events" });
    expect(within(rowWith(table, "run.trigger")).getByText("—")).toBeInTheDocument();
    const first = rowWith(table, "project.create");
    expect(within(first).getByText(/"repoFullName": "acme\/billing-api"/).closest("details")).not.toHaveAttribute("open");
  });

  it("the URL filters are sent to the API with the page size", async () => {
    signedIn();
    renderRoute("/orgs/org1/audit?action=run.trigger&targetId=123");

    await screen.findByRole("table", { name: "Audit events" });
    expect(auditCalls[0]?.get("action")).toBe("run.trigger");
    expect(auditCalls[0]?.get("targetId")).toBe("123");
    expect(auditCalls[0]?.get("limit")).toBe("50");
  });
});

describe("parseAuditSearch", () => {
  it("keeps the text filters", () => {
    expect(parseAuditSearch({ actor: "u1", action: "run.trigger", targetType: "run", targetId: "r9" })).toEqual({
      actor: "u1",
      action: "run.trigger",
      targetType: "run",
      targetId: "r9",
    });
  });

  it("reads a numeric value as text", () => {
    expect(parseAuditSearch({ targetId: 123 })).toEqual({ targetId: "123" });
  });

  it("drops empty and whitespace-only values, and trims the rest", () => {
    expect(parseAuditSearch({ actor: "", action: "   ", targetType: " run " })).toEqual({ targetType: "run" });
  });

  it("drops values that are neither text nor a number", () => {
    expect(parseAuditSearch({ actor: true, targetId: null, action: ["run.trigger"] })).toEqual({});
  });

  it("keeps real calendar dates, including a leap day", () => {
    expect(parseAuditSearch({ from: "2026-02-28", to: "2028-02-29" })).toEqual({ from: "2026-02-28", to: "2028-02-29" });
  });

  it("drops dates that are not real calendar days, or not YYYY-MM-DD", () => {
    expect(parseAuditSearch({ from: "2026-02-30", to: "2026-13-01" })).toEqual({});
    expect(parseAuditSearch({ from: "2026-2-1", to: "not-a-date" })).toEqual({});
  });
});
