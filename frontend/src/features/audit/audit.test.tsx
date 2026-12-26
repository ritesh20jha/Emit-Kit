import { act, fireEvent, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { FeatureFlag } from "@/lib/features";
import type { components } from "@/lib/api/generated/schema";
import { auditEvents, auditHandlers, auditPage } from "@/test/msw/handlers/audit";
import { defaultMe } from "@/test/msw/handlers/me";
import { qk } from "@/lib/api/queryKeys";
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

// jsdom lacks the pointer-capture and scroll APIs that Radix Select calls when it opens.
Element.prototype.hasPointerCapture = () => false;
Element.prototype.releasePointerCapture = () => {};
Element.prototype.scrollIntoView = () => {};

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

  it("a viewer with the flag off sees 'not available', not 'no access': the flag is checked first", async () => {
    signedIn("VIEWER", []);
    renderRoute("/orgs/org1/audit");

    expect(await screen.findByText(NOT_AVAILABLE)).toBeInTheDocument();
    expect(screen.queryByText(NO_ACCESS)).not.toBeInTheDocument();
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
    expect(screen.queryByRole("group", { name: "Audit filters" })).not.toBeInTheDocument();
    expect(screen.queryByLabelText("Actor")).not.toBeInTheDocument();
    // A request the page would send is not on the wire at once, so the count is read after a settle.
    await act(() => new Promise((resolve) => setTimeout(resolve, 100)));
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

  it("treats the Action sentinel 'all' as unset, so a URL cannot send it as an action", () => {
    expect(parseAuditSearch({ action: "all" })).toEqual({});
    expect(parseAuditSearch({ action: "run.trigger" })).toEqual({ action: "run.trigger" });
  });

  it("drops values that are neither text nor a number", () => {
    expect(parseAuditSearch({ actor: true, targetId: null, action: ["run.trigger"] })).toEqual({});
  });

  it("keeps real calendar dates, including a leap day", () => {
    expect(parseAuditSearch({ from: "2026-02-28", to: "2028-02-29" })).toEqual({ from: "2026-02-28", to: "2028-02-29" });
  });

  it("keeps the first and last years a date may have, 1000 and 9998", () => {
    expect(parseAuditSearch({ from: "1000-01-01", to: "9998-12-31" })).toEqual({ from: "1000-01-01", to: "9998-12-31" });
  });

  it("drops years outside 1000 to 9998, so a year being typed (0020) or 9999 is never sent", () => {
    expect(parseAuditSearch({ from: "0020-01-01" })).toEqual({});
    expect(parseAuditSearch({ from: "0999-12-31" })).toEqual({});
    expect(parseAuditSearch({ to: "9999-12-31" })).toEqual({});
  });

  it("drops dates that are not real calendar days, or not YYYY-MM-DD", () => {
    expect(parseAuditSearch({ from: "2026-02-30", to: "2026-13-01" })).toEqual({});
    expect(parseAuditSearch({ from: "2026-2-1", to: "not-a-date" })).toEqual({});
  });
});

/** Two pages: the first holds one event and a cursor, the second the other event and no cursor. */
function pagedAudit(onCursor?: (cursor: string | null) => Response | undefined) {
  server.use(
    http.get(AUDIT_PATH, ({ request }) => {
      const cursor = new URL(request.url).searchParams.get("cursor");
      const custom = onCursor?.(cursor);
      if (custom) return custom;
      return HttpResponse.json(
        cursor === "c2" ? { items: [auditEvents[1]], nextCursor: null } : { items: [auditEvents[0]], nextCursor: "c2" },
      );
    }),
  );
}

const LAST_AUDIT_CALL = (): URLSearchParams => {
  const last = auditCalls.at(-1);
  if (last === undefined) throw new Error("no audit request was sent");
  return last;
};

describe("audit filters in the URL", () => {
  it("filters are read from the URL on load", async () => {
    signedIn();
    renderRoute("/orgs/org1/audit?actor=u1&action=run.trigger&targetType=run&targetId=r9&from=2026-11-01&to=2026-11-30");

    await screen.findByRole("table", { name: "Audit events" });
    expect(screen.getByLabelText("Actor")).toHaveValue("u1");
    expect(screen.getByRole("combobox", { name: "Action" })).toHaveTextContent("run.trigger");
    expect(screen.getByLabelText("Target type")).toHaveValue("run");
    expect(screen.getByLabelText("Target id")).toHaveValue("r9");
    expect(screen.getByLabelText("From")).toHaveValue("2026-11-01");
    expect(screen.getByLabelText("To")).toHaveValue("2026-11-30");
    expect(LAST_AUDIT_CALL().get("actor")).toBe("u1");
    expect(LAST_AUDIT_CALL().get("action")).toBe("run.trigger");
    expect(LAST_AUDIT_CALL().get("targetId")).toBe("r9");
  });

  it("the filters are one labelled group", async () => {
    signedIn();
    renderRoute("/orgs/org1/audit");

    const group = await screen.findByRole("group", { name: "Audit filters" });
    expect(group).toContainElement(screen.getByLabelText("Actor"));
  });

  it("the numeric target id in the URL is read back as text in the box and the request", async () => {
    signedIn();
    renderRoute("/orgs/org1/audit?targetId=123");

    await screen.findByRole("table", { name: "Audit events" });
    expect(screen.getByLabelText("Target id")).toHaveValue("123");
    expect(LAST_AUDIT_CALL().get("targetId")).toBe("123");
  });

  it("changing a filter writes it to the URL and refetches from the first page", async () => {
    const user = userEvent.setup();
    signedIn();
    pagedAudit();
    const router = renderRoute("/orgs/org1/audit");

    await user.click(await screen.findByRole("button", { name: "Load more" }));
    await waitFor(() => expect(LAST_AUDIT_CALL().get("cursor")).toBe("c2"));
    await user.type(screen.getByLabelText("Target type"), "run");

    await waitFor(() => expect(router.state.location.search).toEqual({ targetType: "run" }));
    expect(LAST_AUDIT_CALL().get("cursor")).toBeNull();
    expect(LAST_AUDIT_CALL().get("targetType")).toBe("run");
  });

  it("choosing an action writes the URL at once as a new history entry, and typing replaces the entry", async () => {
    const user = userEvent.setup();
    signedIn();
    const router = renderRoute("/orgs/org1/audit");
    const push = vi.spyOn(router.history, "push");
    const replace = vi.spyOn(router.history, "replace");

    await user.click(await screen.findByRole("combobox", { name: "Action" }));
    await user.click(await screen.findByRole("option", { name: "run.trigger" }));

    await waitFor(() => expect(router.state.location.search).toEqual({ action: "run.trigger" }));
    expect(push).toHaveBeenCalledTimes(1);
    expect(replace).not.toHaveBeenCalled();

    await user.type(screen.getByLabelText("Actor"), "u1");
    await waitFor(() => expect(router.state.location.search).toEqual({ action: "run.trigger", actor: "u1" }));
    expect(replace).toHaveBeenCalled();
  });

  it("the Action select shows 'All actions' when no action is set, and choosing it removes the filter", async () => {
    const user = userEvent.setup();
    signedIn();
    const router = renderRoute("/orgs/org1/audit?action=run.trigger");

    await screen.findByRole("table", { name: "Audit events" });
    await user.click(screen.getByRole("combobox", { name: "Action" }));
    await user.click(await screen.findByRole("option", { name: "All actions" }));

    await waitFor(() => expect(router.state.location.search).toEqual({}));
    expect(screen.getByRole("combobox", { name: "Action" })).toHaveTextContent("All actions");
  });

  it("clear all removes every filter from the URL and from the request", async () => {
    const user = userEvent.setup();
    signedIn();
    const router = renderRoute("/orgs/org1/audit?actor=u1&action=run.trigger&from=2026-11-01");

    await screen.findByRole("table", { name: "Audit events" });
    await user.click(screen.getByRole("button", { name: "Clear all" }));

    await waitFor(() => expect(router.state.location.search).toEqual({}));
    expect(screen.getByLabelText("Actor")).toHaveValue("");
    expect(LAST_AUDIT_CALL().get("actor")).toBeNull();
    expect(LAST_AUDIT_CALL().get("action")).toBeNull();
  });

  it("the text in the box keeps a trailing space while the URL holds the trimmed value", async () => {
    const user = userEvent.setup();
    signedIn();
    const router = renderRoute("/orgs/org1/audit");

    await user.type(await screen.findByLabelText("Actor"), "u1 ");

    await waitFor(() => expect(router.state.location.search).toEqual({ actor: "u1" }));
    expect(screen.getByLabelText("Actor")).toHaveValue("u1 ");
  });

  it("the filter bar keeps focus while the results reload", async () => {
    const user = userEvent.setup();
    signedIn();
    renderRoute("/orgs/org1/audit");

    const targetType = await screen.findByLabelText("Target type");
    await user.click(targetType);
    await user.type(targetType, "r");

    await waitFor(() => expect(LAST_AUDIT_CALL().get("targetType")).toBe("r"));
    await screen.findByRole("table", { name: "Audit events" });
    expect(targetType).toHaveFocus();
  });

  it.each([
    ["2026-11-01", "2026-11-30", "2026-11-01T00:00:00Z", "2026-12-01T00:00:00Z"],
    ["2026-12-01", "2026-12-01", "2026-12-01T00:00:00Z", "2026-12-02T00:00:00Z"],
    ["2026-01-01", "2026-12-31", "2026-01-01T00:00:00Z", "2027-01-01T00:00:00Z"],
    ["2026-01-01", "2028-02-29", "2026-01-01T00:00:00Z", "2028-03-01T00:00:00Z"],
    ["2026-01-01", "9998-12-31", "2026-01-01T00:00:00Z", "9999-01-01T00:00:00Z"],
  ])("from %s to %s is sent as the instants from %s and before %s", async (from, to, sentFrom, sentTo) => {
    signedIn();
    renderRoute(`/orgs/org1/audit?from=${from}&to=${to}`);

    await screen.findByRole("table", { name: "Audit events" });
    expect(LAST_AUDIT_CALL().get("from")).toBe(sentFrom);
    expect(LAST_AUDIT_CALL().get("to")).toBe(sentTo);
  });

  it("from after to shows 'From must be on or before To', sends no request, and shows no table or empty state", async () => {
    signedIn();
    renderRoute("/orgs/org1/audit?from=2026-12-02&to=2026-12-01");

    expect(await screen.findByRole("alert")).toHaveTextContent("From must be on or before To");
    expect(screen.queryByRole("table", { name: "Audit events" })).not.toBeInTheDocument();
    expect(screen.queryByText("Loading audit events…")).not.toBeInTheDocument();
    expect(screen.queryByText("No audit events match these filters")).not.toBeInTheDocument();
    expect(screen.getByLabelText("From")).toHaveValue("2026-12-02");
    expect(auditCalls).toHaveLength(0);
  });

  it.each(["0020-01-01", "9999-12-31"])(
    "a year being typed (%s) is not committed to the URL, and the box keeps it",
    async (typed) => {
      signedIn();
      const router = renderRoute("/orgs/org1/audit?from=2026-01-01");
      await screen.findByRole("table", { name: "Audit events" });

      fireEvent.change(screen.getByLabelText("From"), { target: { value: typed } });

      await waitFor(() => expect(router.state.location.search).toEqual({}));
      expect(screen.getByLabelText("From")).toHaveValue(typed);
      expect(LAST_AUDIT_CALL().has("from")).toBe(false);
    },
  );

  it("an invalid date in the URL is ignored", async () => {
    signedIn();
    renderRoute("/orgs/org1/audit?from=2026-02-30");

    await screen.findByRole("table", { name: "Audit events" });
    expect(LAST_AUDIT_CALL().get("from")).toBeNull();
    expect(screen.getByLabelText("From")).toHaveValue("");
  });
});

describe("audit load more", () => {
  it("load more appends the next page using nextCursor", async () => {
    const user = userEvent.setup();
    signedIn();
    pagedAudit();
    renderRoute("/orgs/org1/audit");

    const table = await screen.findByRole("table", { name: "Audit events" });
    expect(within(table).queryByText("run.trigger")).not.toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Load more" }));

    expect(await within(table).findByText("run.trigger")).toBeInTheDocument();
    expect(within(table).getByText("project.create")).toBeInTheDocument();
    expect(LAST_AUDIT_CALL().get("cursor")).toBe("c2");
    expect(LAST_AUDIT_CALL().get("limit")).toBe("50");
  });

  it("load more is hidden when nextCursor is null", async () => {
    signedIn();
    renderRoute("/orgs/org1/audit");

    await screen.findByRole("table", { name: "Audit events" });
    expect(screen.queryByRole("button", { name: "Load more" })).not.toBeInTheDocument();
  });

  it("while the next page loads, load more is busy and a second click sends nothing", async () => {
    const user = userEvent.setup();
    signedIn();
    server.use(
      http.get(AUDIT_PATH, ({ request }) => {
        if (new URL(request.url).searchParams.get("cursor") === "c2") return new Promise<never>(() => {});
        return HttpResponse.json({ items: [auditEvents[0]], nextCursor: "c2" });
      }),
    );
    renderRoute("/orgs/org1/audit");

    const loadMore = await screen.findByRole("button", { name: "Load more" });
    await user.click(loadMore);

    await waitFor(() => expect(loadMore).toHaveAttribute("aria-busy", "true"));
    expect(loadMore).toHaveAttribute("aria-disabled", "true");
    await user.click(loadMore);
    expect(auditCalls.filter((params) => params.get("cursor") === "c2")).toHaveLength(1);
  });

  it("a failed next page keeps the rows, says so, and Load more retries it", async () => {
    const user = userEvent.setup();
    signedIn();
    let failing = true;
    const detail = "The audit store is busy. Try again shortly.";
    pagedAudit((cursor) =>
      cursor === "c2" && failing
        ? HttpResponse.json({ type: "about:blank", title: "Storage", status: 500, code: "STORAGE_ERROR", detail }, { status: 500 })
        : undefined,
    );
    renderRoute("/orgs/org1/audit");

    await screen.findByText("project.create");
    await user.click(screen.getByRole("button", { name: "Load more" }));

    const alert = await screen.findByRole("alert");
    expect(within(alert).getByText(detail)).toBeInTheDocument();
    expect(within(alert).getByText("Load more to try again.")).toBeInTheDocument();
    expect(alert.textContent).toBe(`${detail}Load more to try again.STORAGE_ERROR`);
    expect(screen.getByText("project.create")).toBeInTheDocument();
    failing = false;
    await user.click(screen.getByRole("button", { name: "Load more" }));

    expect(await screen.findByText("run.trigger")).toBeInTheDocument();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
  });

  it("a 403 on the next page shows NoAccessState even with rows cached", async () => {
    const user = userEvent.setup();
    signedIn();
    pagedAudit((cursor) =>
      cursor === "c2"
        ? HttpResponse.json({ type: "about:blank", title: "Forbidden", status: 403, code: "FORBIDDEN" }, { status: 403 })
        : undefined,
    );
    renderRoute("/orgs/org1/audit");

    await screen.findByText("project.create");
    await user.click(screen.getByRole("button", { name: "Load more" }));

    expect(await screen.findByText(NO_ACCESS)).toBeInTheDocument();
    expect(screen.queryByRole("table", { name: "Audit events" })).not.toBeInTheDocument();
  });

  it("a 403 on a background refetch shows NoAccessState even with rows cached", async () => {
    signedIn();
    renderRoute("/orgs/org1/audit");
    await screen.findByRole("table", { name: "Audit events" });

    server.use(
      http.get(AUDIT_PATH, () =>
        HttpResponse.json({ type: "about:blank", title: "Forbidden", status: 403, code: "FORBIDDEN" }, { status: 403 }),
      ),
    );
    window.dispatchEvent(new Event("visibilitychange"));

    expect(await screen.findByText(NO_ACCESS)).toBeInTheDocument();
    expect(screen.queryByRole("table", { name: "Audit events" })).not.toBeInTheDocument();
  });

  it("another background refetch failure keeps the rows", async () => {
    signedIn();
    const router = renderRoute("/orgs/org1/audit");
    await screen.findByRole("table", { name: "Audit events" });

    server.use(
      http.get(AUDIT_PATH, () =>
        HttpResponse.json({ type: "about:blank", title: "Storage", status: 500, code: "STORAGE_ERROR" }, { status: 500 }),
      ),
    );
    window.dispatchEvent(new Event("visibilitychange"));

    await waitFor(() => expect(auditQueryState(router)?.status).toBe("error"));
    expect(screen.getByRole("table", { name: "Audit events" })).toBeInTheDocument();
    expect(screen.getByText("project.create")).toBeInTheDocument();
    // Only a failed next page says so. A failed refresh keeps the rows quietly.
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
  });

  it("the filter bar stays mounted and keeps its typed value when the results fail", async () => {
    signedIn();
    let release = () => {};
    server.use(
      http.get(AUDIT_PATH, () =>
        new Promise<Response>((resolve) => {
          release = () => resolve(HttpResponse.json({ type: "about:blank", title: "Storage", status: 500, code: "STORAGE_ERROR" }, { status: 500 }));
        }),
      ),
    );
    renderRoute("/orgs/org1/audit?actor=u1");

    const actor = await screen.findByLabelText("Actor");
    await waitFor(() => expect(auditCalls).toHaveLength(1));
    release();

    expect(await screen.findByRole("alert")).toHaveTextContent("STORAGE_ERROR");
    expect(screen.getByLabelText("Actor")).toBe(actor);
    expect(actor).toHaveValue("u1");
  });
});

describe("audit table layout", () => {
  it("below 768 px each card labels its actor, target and metadata", async () => {
    stubViewport(400);
    signedIn();
    renderRoute("/orgs/org1/audit");

    const list = await screen.findByRole("list", { name: "Audit events" });
    const card = within(list).getAllByRole("listitem")[0];
    if (card === undefined) throw new Error("no card rendered");
    expect(within(card).getByText("Actor", { selector: "span" })).toBeInTheDocument();
    expect(within(card).getByText("Target", { selector: "span" })).toBeInTheDocument();
    expect(within(card).getByText("Metadata", { selector: "span" })).toBeInTheDocument();
    expect(within(card).getByText("project p1")).toBeInTheDocument();
  });

  it("each metadata disclosure and its JSON have a name that says which event they belong to", async () => {
    signedIn();
    renderRoute("/orgs/org1/audit");

    const name = "Metadata for project.create at 2026-12-20T09:15:00Z";
    const disclosure = await screen.findByRole("group", { name });
    expect(within(disclosure).getByText("Metadata")).toBeInTheDocument();
    expect(within(disclosure).getByRole("region", { name })).toHaveTextContent('"repoFullName": "acme/billing-api"');
  });
});

/** The audit query's cached state, read from the query client the router was built with. */
function auditQueryState(router: ReturnType<typeof renderRoute>, filters: Record<string, unknown> = {}) {
  return router.options.context.queryClient.getQueryState(qk.orgs.audit("org1", filters));
}

describe("audit filter history and URL params", () => {
  it("Clear all adds a history entry, so Back returns to the filters it cleared", async () => {
    const user = userEvent.setup();
    signedIn();
    const router = renderRoute("/orgs/org1/audit?actor=u1");
    await screen.findByRole("table", { name: "Audit events" });
    const push = vi.spyOn(router.history, "push");
    const replace = vi.spyOn(router.history, "replace");

    await user.click(screen.getByRole("button", { name: "Clear all" }));

    await waitFor(() => expect(router.state.location.search).toEqual({}));
    expect(push).toHaveBeenCalledTimes(1);
    expect(replace).not.toHaveBeenCalled();
  });

  it("emptying the last text filter replaces the history entry", async () => {
    const user = userEvent.setup();
    signedIn();
    const router = renderRoute("/orgs/org1/audit?actor=u1");
    await screen.findByRole("table", { name: "Audit events" });
    const push = vi.spyOn(router.history, "push");
    const replace = vi.spyOn(router.history, "replace");

    await user.clear(screen.getByLabelText("Actor"));

    await waitFor(() => expect(router.state.location.search).toEqual({}));
    expect(replace).toHaveBeenCalled();
    expect(push).not.toHaveBeenCalled();
  });

  it("a date edit replaces the history entry", async () => {
    const user = userEvent.setup();
    signedIn();
    const router = renderRoute("/orgs/org1/audit");
    await screen.findByRole("table", { name: "Audit events" });
    const push = vi.spyOn(router.history, "push");
    const replace = vi.spyOn(router.history, "replace");

    await user.type(screen.getByLabelText("From"), "2026-11-01");

    await waitFor(() => expect(router.state.location.search).toEqual({ from: "2026-11-01" }));
    expect(replace).toHaveBeenCalled();
    expect(push).not.toHaveBeenCalled();
  });

  it("an unknown URL param reaches neither the request, the query key nor the URL the filter bar writes", async () => {
    const user = userEvent.setup();
    signedIn();
    const router = renderRoute("/orgs/org1/audit?page=2");
    await screen.findByRole("table", { name: "Audit events" });
    expect(LAST_AUDIT_CALL().has("page")).toBe(false);

    await user.type(screen.getByLabelText("Actor"), "u1");

    await waitFor(() => expect(router.state.location.search).toEqual({ actor: "u1" }));
    expect(LAST_AUDIT_CALL().get("actor")).toBe("u1");
    expect(LAST_AUDIT_CALL().has("page")).toBe(false);
    const keys = router.options.context.queryClient
      .getQueryCache()
      .findAll({ queryKey: ["orgs", "org1", "audit"] })
      .map((query) => query.queryKey);
    expect(keys.every((key) => !JSON.stringify(key).includes("page"))).toBe(true);
  });

  it("action=all in the URL is no filter: nothing is sent, the box shows 'All actions' once", async () => {
    const user = userEvent.setup();
    signedIn();
    renderRoute("/orgs/org1/audit?action=all");

    await screen.findByRole("table", { name: "Audit events" });
    expect(LAST_AUDIT_CALL().has("action")).toBe(false);
    await user.click(screen.getByRole("combobox", { name: "Action" }));
    expect(await screen.findAllByRole("option", { name: "All actions" })).toHaveLength(1);
  });

  it("an action in the URL that is not in the list is shown in the box, not left blank", async () => {
    signedIn();
    renderRoute("/orgs/org1/audit?action=custom.action");

    await screen.findByRole("table", { name: "Audit events" });
    expect(screen.getByRole("combobox", { name: "Action" })).toHaveTextContent("custom.action");
    expect(LAST_AUDIT_CALL().get("action")).toBe("custom.action");
  });

  it("an outside change after a commit (Back) updates the box", async () => {
    const user = userEvent.setup();
    signedIn();
    const router = renderRoute("/orgs/org1/audit");
    await user.type(await screen.findByLabelText("Actor"), "u1");
    await waitFor(() => expect(router.state.location.search).toEqual({ actor: "u1" }));

    await act(() => router.navigate({ to: "/orgs/$orgId/audit", params: { orgId: "org1" }, search: { actor: "zzz" } }));

    await waitFor(() => expect(screen.getByLabelText("Actor")).toHaveValue("zzz"));
  });
});

describe("audit org switch", () => {
  it("switching org by navigation does not carry a pending filter draft into the new org", async () => {
    const user = userEvent.setup();
    const twoOrgs = { ...me(), orgs: [...me().orgs, { orgId: "org2", name: "Beta", slug: "beta", isPersonal: false, role: "ADMIN" as Role }] };
    server.use(http.get(ME_PATH, () => HttpResponse.json(twoOrgs)));
    const router = renderRoute("/orgs/org1/audit");
    await screen.findByRole("table", { name: "Audit events" });
    // Org2's flag is loaded first, so it is cached: the switch then keeps the filter bar mounted, as it does for a returning user.
    await act(() => router.navigate({ to: "/orgs/$orgId/audit", params: { orgId: "org2" } }));
    await screen.findByRole("table", { name: "Audit events" });
    await act(() => router.navigate({ to: "/orgs/$orgId/audit", params: { orgId: "org1" } }));

    // The draft is typed and the org changes inside the pause, so the pause is still pending at the switch.
    await user.type(await screen.findByLabelText("Actor"), "u1");
    await act(() => router.navigate({ to: "/orgs/$orgId/audit", params: { orgId: "org2" } }));
    expect(screen.getByLabelText("Actor")).toHaveValue("");

    // Let the pause run out. A draft that survived the switch would now be sent into org2.
    await act(() => new Promise((resolve) => setTimeout(resolve, 450)));
    expect(router.state.location.pathname).toBe("/orgs/org2/audit");
    expect(router.state.location.search).toEqual({});
    expect(screen.getByLabelText("Actor")).toHaveValue("");
  });
});

describe("audit CSV export", () => {
  const EXPORT_NAME = { name: "Export CSV" };

  it("admin sees the export link", async () => {
    signedIn();
    renderRoute("/orgs/org1/audit");

    expect(await screen.findByRole("link", EXPORT_NAME)).toBeInTheDocument();
  });

  it("export link href carries the current filters, converted dates and format=csv, and no cursor", async () => {
    signedIn();
    renderRoute(
      "/orgs/org1/audit?actor=u1&action=run.trigger&targetType=release%2Fv1%20%26%20beta&targetId=123&from=2026-11-01&to=2026-11-30",
    );

    const link = await screen.findByRole("link", EXPORT_NAME);
    const href = new URL(link.getAttribute("href") ?? "", window.location.origin);
    expect(href.pathname).toBe("/api/v1/orgs/org1/audit");
    expect(Object.fromEntries(href.searchParams)).toEqual({
      actor: "u1",
      action: "run.trigger",
      targetType: "release/v1 & beta",
      targetId: "123",
      from: "2026-11-01T00:00:00Z",
      to: "2026-12-01T00:00:00Z",
      format: "csv",
    });
  });

  it("export link has download attribute", async () => {
    signedIn();
    renderRoute("/orgs/org1/audit");

    expect(await screen.findByRole("link", EXPORT_NAME)).toHaveAttribute("download");
  });

  it("editor sees NoAccessState, no table and no export link", async () => {
    signedIn("EDITOR");
    renderRoute("/orgs/org1/audit");

    expect(await screen.findByText(NO_ACCESS)).toBeInTheDocument();
    expect(screen.queryByRole("table", { name: "Audit events" })).not.toBeInTheDocument();
    expect(screen.queryByRole("link", EXPORT_NAME)).not.toBeInTheDocument();
  });

  it("no export link while from is after to, since the API would answer 400", async () => {
    signedIn();
    renderRoute("/orgs/org1/audit?from=2026-12-02&to=2026-12-01");

    expect(await screen.findByRole("alert")).toHaveTextContent("From must be on or before To");
    expect(screen.queryByRole("link", EXPORT_NAME)).not.toBeInTheDocument();
  });

  it("no export link when the flag is off", async () => {
    signedIn("ADMIN", []);
    renderRoute("/orgs/org1/audit");

    expect(await screen.findByText(NOT_AVAILABLE)).toBeInTheDocument();
    expect(screen.queryByRole("link", EXPORT_NAME)).not.toBeInTheDocument();
  });

  it("no export link while the flag is pending", async () => {
    server.use(
      http.get(ME_PATH, ({ request }) =>
        new URL(request.url).searchParams.has("orgId") ? new Promise<never>(() => {}) : HttpResponse.json(me()),
      ),
    );
    renderRoute("/orgs/org1/audit");

    expect(await screen.findByText("Loading audit events…")).toBeInTheDocument();
    expect(screen.queryByRole("link", EXPORT_NAME)).not.toBeInTheDocument();
  });

  it("no export link when the flag request failed", async () => {
    server.use(
      http.get(ME_PATH, ({ request }) =>
        new URL(request.url).searchParams.has("orgId") ? HttpResponse.json(ORG_SCOPED_FAILURE, { status: 500 }) : HttpResponse.json(me()),
      ),
    );
    renderRoute("/orgs/org1/audit");

    expect(await screen.findByRole("alert")).toHaveTextContent("INTERNAL");
    expect(screen.queryByRole("link", EXPORT_NAME)).not.toBeInTheDocument();
  });
});
