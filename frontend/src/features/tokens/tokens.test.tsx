import { act, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import type { components } from "@/lib/api/generated/schema";
import { formatDate } from "@/lib/utils/dates";
import type { FeatureFlag } from "@/lib/features";
import { qk } from "@/lib/api/queryKeys";
import { defaultMe } from "@/test/msw/handlers/me";
import { server } from "@/test/msw/server";
import { renderRoute } from "@/test/renderRoute";

type Role = components["schemas"]["Role"];
type MeResponse = components["schemas"]["MeResponse"];
type MemberResponse = components["schemas"]["MemberResponse"];
type TokenResponse = components["schemas"]["TokenResponse"];

const ME_PATH = "/api/v1/me";
const TOKENS_PATH = "/api/v1/orgs/:orgId/tokens";
const MEMBERS_PATH = "/api/v1/orgs/:orgId/members";
const ROUTE = "/orgs/org1/settings/tokens";
const NOT_AVAILABLE = "API tokens are not available for this organization.";
const NO_ACCESS = "You need admin access to manage API tokens. Ask an org admin.";
const ORG_SCOPED_FAILURE = { type: "about:blank", title: "Server error", status: 500, code: "INTERNAL" };

const tokens: TokenResponse[] = [
  {
    id: "t1",
    name: "CI deploy",
    prefix: "Ab12Cd34",
    scopes: ["runs:trigger", "runs:read"],
    createdBy: "octocat",
    createdAt: "2026-11-01T10:00:00Z",
    lastUsedAt: "2026-12-20T09:15:00Z",
    expiresAt: "2027-03-01T00:00:00Z",
  },
  {
    id: "t2",
    name: "Docs bot",
    prefix: "Zz99Yy00",
    scopes: ["specs:read", "legacy:scope"],
    createdBy: "hubot",
    createdAt: "2026-11-05T10:00:00Z",
    lastUsedAt: null,
    expiresAt: null,
  },
];

/** Every request the page sends, by path, so a test can check what went over the wire. */
let requests: string[] = [];

// jsdom lacks the pointer-capture and scroll APIs that Radix calls when a menu opens.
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

/** The phone card that holds `text`. */
function cardWith(list: HTMLElement, text: string): HTMLElement {
  const card = within(list).getByText(text).closest("li");
  if (card === null) throw new Error(`no card holds ${text}`);
  return card;
}

function me(role: Role = "ADMIN", features: FeatureFlag[] = ["API_TOKENS"]): MeResponse {
  return { ...defaultMe, orgs: [{ orgId: "org1", name: "Acme", slug: "acme", isPersonal: false, role }], features };
}

/** Signs the user in for every /me request, the org-scoped flag request included. */
function signedIn(role: Role = "ADMIN", features: FeatureFlag[] = ["API_TOKENS"]) {
  server.use(http.get(ME_PATH, () => HttpResponse.json(me(role, features))));
}

/** Two admins and an editor, so the NoAccessState line has more than one login to list. */
const members: MemberResponse[] = [
  { userId: "u1", login: "octocat", name: "Octo Cat", avatarUrl: "https://example.test/octo.png", role: "ADMIN", roleSource: "SYNC" },
  { userId: "u2", login: "monalisa", name: null, avatarUrl: "https://example.test/mona.png", role: "ADMIN", roleSource: "SYNC" },
  { userId: "u3", login: "hubot", name: "Hubot", avatarUrl: "https://example.test/hubot.png", role: "EDITOR", roleSource: "MANUAL" },
];

function tokenRequests(): string[] {
  return requests.filter((path) => path.endsWith("/tokens"));
}

function memberRequests(): string[] {
  return requests.filter((path) => path.endsWith("/members"));
}

beforeEach(() => {
  stubViewport(1280);
  requests = [];
  server.use(
    http.get(TOKENS_PATH, () => HttpResponse.json(tokens)),
    http.get(MEMBERS_PATH, () => HttpResponse.json(members)),
  );
  server.events.on("request:start", ({ request }) => {
    requests.push(new URL(request.url).pathname);
  });
});

afterEach(() => {
  server.events.removeAllListeners();
});

describe("API tokens page", () => {
  it("admin sees token rows with name, prefix, scopes, last used and expiry", async () => {
    signedIn();
    renderRoute(ROUTE);

    const table = await screen.findByRole("table", { name: "API tokens" });
    expect(within(table).getAllByRole("row")).toHaveLength(tokens.length + 1);

    const first = rowWith(table, "CI deploy");
    expect(within(first).getByText("ek_Ab12Cd34_…")).toBeInTheDocument();
    expect(within(first).getByText("Trigger runs")).toBeInTheDocument();
    expect(within(first).getByText("Read runs")).toBeInTheDocument();
    expect(within(first).getByText(formatDate("2026-12-20T09:15:00Z"))).toBeInTheDocument();
    expect(within(first).getByText(formatDate("2027-03-01T00:00:00Z"))).toBeInTheDocument();
    // The desktop column keeps its badges at the start; only the phone card right-aligns them.
    expect(within(first).getByText("Trigger runs").parentElement).not.toHaveClass("justify-end");
    expect(within(first).getByText(formatDate("2026-12-20T09:15:00Z")).closest("time")).not.toHaveAttribute("title");

    const second = rowWith(table, "Docs bot");
    expect(within(second).getByText("ek_Zz99Yy00_…")).toBeInTheDocument();
    expect(within(second).getByText("Read specs")).toBeInTheDocument();
    // A scope this page has no label for is shown as its wire value.
    expect(within(second).getByText("legacy:scope")).toBeInTheDocument();
    expect(within(second).getByText("Never")).toBeInTheDocument();
    expect(within(second).getByText("No expiry")).toBeInTheDocument();

    expect(screen.getByRole("heading", { name: "API tokens", level: 2 })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Create token" })).toBeInTheDocument();
  });

  it("a phone width shows the same facts as a card per token", async () => {
    stubViewport(375);
    signedIn();
    renderRoute(ROUTE);

    const list = await screen.findByRole("list", { name: "API tokens" });
    expect(screen.queryByRole("table", { name: "API tokens" })).not.toBeInTheDocument();
    expect(within(list).getAllByRole("listitem")).toHaveLength(tokens.length);

    const first = cardWith(list, "CI deploy");
    expect(within(first).getByText("ek_Ab12Cd34_…")).toBeInTheDocument();
    expect(within(first).getByText("Trigger runs")).toBeInTheDocument();
    expect(within(first).getByText("Read runs")).toBeInTheDocument();
    expect(within(first).getByText(formatDate("2026-12-20T09:15:00Z"))).toBeInTheDocument();
    expect(within(first).getByText(formatDate("2027-03-01T00:00:00Z"))).toBeInTheDocument();

    expect(within(first).getByText("Trigger runs").parentElement).toHaveClass("justify-end");

    const second = cardWith(list, "Docs bot");
    expect(within(second).getByText("ek_Zz99Yy00_…")).toBeInTheDocument();
    expect(within(second).getByText("legacy:scope")).toBeInTheDocument();
    expect(within(second).getByText("Never")).toBeInTheDocument();
    expect(within(second).getByText("No expiry")).toBeInTheDocument();
  });

  it("editor sees NoAccessState instead of the list, and no tokens request is sent", async () => {
    signedIn("EDITOR");
    renderRoute(ROUTE);

    expect(await screen.findByText(NO_ACCESS)).toBeInTheDocument();
    expect(screen.queryByRole("table", { name: "API tokens" })).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Create token" })).not.toBeInTheDocument();
    // The admins line comes from the members request, so waiting for it lets the page settle first.
    await screen.findByText("Org admins: octocat, monalisa");
    expect(tokenRequests()).toHaveLength(0);
  });

  it("NoAccessState lists the admin logins, and the members request runs only for a user without the permission", async () => {
    signedIn("EDITOR");
    renderRoute(ROUTE);

    expect(await screen.findByText("Org admins: octocat, monalisa")).toBeInTheDocument();
    expect(memberRequests()).toHaveLength(1);
  });

  it("an admin does not request the members list", async () => {
    signedIn();
    renderRoute(ROUTE);

    await screen.findByRole("table", { name: "API tokens" });
    expect(memberRequests()).toHaveLength(0);
  });

  it("empty list shows the create button and an explanation", async () => {
    signedIn();
    server.use(http.get(TOKENS_PATH, () => HttpResponse.json([])));
    renderRoute(ROUTE);

    expect(await screen.findByRole("heading", { name: "No API tokens yet" })).toBeInTheDocument();
    expect(screen.getByText("Create a token so scripts and CI can trigger runs and read specs.")).toBeInTheDocument();
    // The empty state holds the only create button; the header button shows only when rows exist.
    expect(screen.getAllByRole("button", { name: "Create token" })).toHaveLength(1);
  });

  it("list error shows ErrorState and retry refetches", async () => {
    const user = userEvent.setup();
    signedIn();
    let calls = 0;
    server.use(
      http.get(TOKENS_PATH, () => {
        calls += 1;
        return HttpResponse.json({ type: "about:blank", title: "Storage", status: 500, code: "STORAGE_ERROR" }, { status: 500 });
      }),
    );
    renderRoute(ROUTE);

    expect(await screen.findByRole("alert")).toHaveTextContent("STORAGE_ERROR");
    server.use(http.get(TOKENS_PATH, () => HttpResponse.json(tokens)));
    await user.click(screen.getByRole("button", { name: "Retry" }));

    expect(await screen.findByRole("table", { name: "API tokens" })).toBeInTheDocument();
    expect(calls).toBe(1);
  });

  it("a list 403 shows NoAccessState, not an error", async () => {
    signedIn();
    server.use(
      http.get(TOKENS_PATH, () =>
        HttpResponse.json({ type: "about:blank", title: "Forbidden", status: 403, code: "FORBIDDEN" }, { status: 403 }),
      ),
    );
    renderRoute(ROUTE);

    expect(await screen.findByText(NO_ACCESS)).toBeInTheDocument();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
  });

  it("a failed background refetch keeps the rows, and a 403 after them shows NoAccessState with no create button", async () => {
    signedIn();
    const router = renderRoute(ROUTE);
    const client = router.options.context.queryClient;
    const table = await screen.findByRole("table", { name: "API tokens" });

    server.use(
      http.get(TOKENS_PATH, () =>
        HttpResponse.json({ type: "about:blank", title: "Storage", status: 500, code: "STORAGE_ERROR" }, { status: 500 }),
      ),
    );
    await act(() => client.refetchQueries({ queryKey: qk.orgs.tokens("org1") }));
    expect(screen.getByRole("table", { name: "API tokens" })).toBeInTheDocument();
    expect(within(table).getByText("CI deploy")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Create token" })).toBeInTheDocument();

    server.use(
      http.get(TOKENS_PATH, () =>
        HttpResponse.json({ type: "about:blank", title: "Forbidden", status: 403, code: "FORBIDDEN" }, { status: 403 }),
      ),
    );
    await act(() => client.refetchQueries({ queryKey: qk.orgs.tokens("org1") }));
    expect(await screen.findByText(NO_ACCESS)).toBeInTheDocument();
    expect(screen.queryByRole("table", { name: "API tokens" })).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Create token" })).not.toBeInTheDocument();
  });

  it("loading shows the skeleton with aria-busy", async () => {
    signedIn();
    server.use(http.get(TOKENS_PATH, () => new Promise<never>(() => {})));
    renderRoute(ROUTE);

    const loading = await screen.findByText("Loading API tokens…");
    expect(loading.parentElement).toHaveAttribute("aria-busy", "true");
    expect(loading.parentElement?.querySelectorAll('[class*="animate-pulse"]')).toHaveLength(3);
  });

  it("token rows never show a full token value", async () => {
    signedIn();
    // The list answer should never carry a plaintext token. This one does, to prove the page does not print it.
    server.use(
      http.get(TOKENS_PATH, () => HttpResponse.json([{ ...tokens[0], token: "ek_Ab12Cd34_plaintextsecretvalue" }])),
    );
    renderRoute(ROUTE);

    await screen.findByRole("table", { name: "API tokens" });
    expect(document.body.textContent).not.toContain("plaintextsecretvalue");
  });

  it("flag off shows 'API tokens are not available for this organization.' and makes no tokens request", async () => {
    signedIn("ADMIN", []);
    renderRoute(ROUTE);

    expect(await screen.findByText(NOT_AVAILABLE)).toBeInTheDocument();
    // A request the page would send is not on the wire at once, so the count is read after a settle.
    await act(() => new Promise((resolve) => setTimeout(resolve, 100)));
    expect(tokenRequests()).toHaveLength(0);
    expect(memberRequests()).toHaveLength(0);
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
    renderRoute(ROUTE);

    expect(await screen.findByRole("alert")).toHaveTextContent("INTERNAL");
    expect(screen.queryByText(NOT_AVAILABLE)).not.toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Retry" }));

    expect(await screen.findByRole("table", { name: "API tokens" })).toBeInTheDocument();
    expect(flagCalls).toBe(2);
    expect(tokenRequests()).toHaveLength(1);
  });
});
