import { onlineManager } from "@tanstack/react-query";
import { act, fireEvent, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import type { components } from "@/lib/api/generated/schema";
import { formatDate } from "@/lib/utils/dates";
import type { FeatureFlag } from "@/lib/features";
import { qk } from "@/lib/api/queryKeys";
import { toast } from "@/ui";
import { defaultMe } from "@/test/msw/handlers/me";
import { server } from "@/test/msw/server";
import { renderRoute } from "@/test/renderRoute";

type Role = components["schemas"]["Role"];
type MeResponse = components["schemas"]["MeResponse"];
type MemberResponse = components["schemas"]["MemberResponse"];
type TokenResponse = components["schemas"]["TokenResponse"];
type CreateTokenRequest = components["schemas"]["CreateTokenRequest"];
type CreateTokenResponse = components["schemas"]["CreateTokenResponse"];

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
// Radix Checkbox measures itself with ResizeObserver, which jsdom does not implement.
globalThis.ResizeObserver ??= class {
  observe() {}
  unobserve() {}
  disconnect() {}
} as unknown as typeof ResizeObserver;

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
  // Toasts live in a module-level store, so one test's toast would show in the next test without this.
  toast.dismiss();
  onlineManager.setOnline(true);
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

const NEW_TOKEN = "ek_Qq11Ww22_newsecretvalue0123456789";
const CREATED: CreateTokenResponse = {
  id: "t3",
  name: "Deploy",
  prefix: "Qq11Ww22",
  scopes: ["runs:trigger"],
  createdAt: "2026-12-27T10:00:00Z",
  expiresAt: null,
  token: NEW_TOKEN,
};

/** A local calendar date as YYYY-MM-DD, `days` from today. */
function localDate(days: number): string {
  const day = new Date();
  const date = new Date(day.getFullYear(), day.getMonth(), day.getDate() + days);
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`;
}

/** What the API should receive for a date: the instant the local day ends. */
function endOfLocalDay(iso: string): string {
  const [y, m, d] = iso.split("-").map(Number) as [number, number, number];
  return new Date(y, m - 1, d, 23, 59, 59, 999).toISOString();
}

/** Answers the create request with the token and records each request body. */
function acceptCreate(): CreateTokenRequest[] {
  const bodies: CreateTokenRequest[] = [];
  server.use(
    http.post(TOKENS_PATH, async ({ request }) => {
      bodies.push((await request.json()) as CreateTokenRequest);
      return HttpResponse.json(CREATED, { status: 201 });
    }),
  );
  return bodies;
}

type User = ReturnType<typeof userEvent.setup>;

async function openCreateDialog(user: User) {
  await user.click(await screen.findByRole("button", { name: "Create token" }));
  return screen.findByRole("dialog", { name: "Create API token" });
}

async function fillName(user: User, dialog: HTMLElement, name: string) {
  await user.type(within(dialog).getByRole("textbox", { name: "Name" }), name);
}

async function pickScope(user: User, dialog: HTMLElement, label: string) {
  await user.click(within(dialog).getByRole("checkbox", { name: label }));
}

async function submitCreate(user: User, dialog: HTMLElement) {
  await user.click(within(dialog).getByRole("button", { name: "Create token" }));
}

describe("create token dialog", () => {
  it("name is required and at most 80 characters", async () => {
    const user = userEvent.setup();
    signedIn();
    const bodies = acceptCreate();
    renderRoute(ROUTE);
    const dialog = await openCreateDialog(user);
    const name = within(dialog).getByRole("textbox", { name: "Name" });
    await pickScope(user, dialog, "Trigger runs");

    await submitCreate(user, dialog);
    expect(await within(dialog).findByText("Enter a name.")).toBeInTheDocument();
    expect(name).toHaveAttribute("aria-invalid", "true");

    await user.type(name, "a".repeat(81));
    await submitCreate(user, dialog);
    expect(await within(dialog).findByText("Use at most 80 characters.")).toBeInTheDocument();
    expect(bodies).toHaveLength(0);

    // The name is trimmed before the length is counted, so spaces around 80 letters are fine.
    await user.clear(name);
    await user.type(name, `  ${"a".repeat(80)}  `);
    await submitCreate(user, dialog);
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]?.name).toBe("a".repeat(80));
  });

  it("at least one scope is required", async () => {
    const user = userEvent.setup();
    signedIn();
    const bodies = acceptCreate();
    renderRoute(ROUTE);
    const dialog = await openCreateDialog(user);
    await fillName(user, dialog, "Deploy");

    await submitCreate(user, dialog);
    await within(dialog).findByText("Choose at least one scope.");
    expect(within(dialog).getByRole("group", { name: "Scopes" })).toHaveAccessibleDescription("Choose at least one scope.");
    for (const box of within(dialog).getAllByRole("checkbox")) {
      expect(box).toHaveAttribute("aria-invalid", "true");
      expect(box).toHaveAccessibleDescription(/Choose at least one scope\./);
    }
    expect(bodies).toHaveLength(0);

    await pickScope(user, dialog, "Read runs");
    await waitFor(() => expect(within(dialog).queryByText("Choose at least one scope.")).not.toBeInTheDocument());
    expect(within(dialog).getByRole("checkbox", { name: "Trigger runs" })).toHaveAttribute("aria-invalid", "false");
    await submitCreate(user, dialog);
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]?.scopes).toEqual(["runs:read"]);
  });

  it("expiry, when set, must be in the future", async () => {
    const user = userEvent.setup();
    signedIn();
    const bodies = acceptCreate();
    renderRoute(ROUTE);
    const dialog = await openCreateDialog(user);
    await fillName(user, dialog, "Deploy");
    await pickScope(user, dialog, "Trigger runs");
    const expiry = within(dialog).getByLabelText("Expires on");

    // Yesterday's end of day has already passed.
    fireEvent.change(expiry, { target: { value: localDate(-1) } });
    await submitCreate(user, dialog);
    expect(await within(dialog).findByText("Pick today or a later date.")).toBeInTheDocument();
    expect(bodies).toHaveLength(0);

    // A typed date the browser could not read leaves the input empty, and its validity says so. Jsdom has no
    // badInput, so the test sets it, as a browser does for a partly typed or impossible date.
    fireEvent.change(expiry, { target: { value: "" } });
    Object.defineProperty(expiry, "validity", { configurable: true, value: { badInput: true } });
    await submitCreate(user, dialog);
    expect(await within(dialog).findByText("Enter a valid date.")).toBeInTheDocument();
    expect(bodies).toHaveLength(0);
  });

  it("submit sends name, scopes and expiresAt; expiry empty sends no expiresAt", async () => {
    const user = userEvent.setup();
    signedIn();
    const bodies = acceptCreate();
    renderRoute(ROUTE);

    const first = await openCreateDialog(user);
    await fillName(user, first, "  CI deploy  ");
    // Clicked out of order: the request still lists the scopes in the form's order.
    await pickScope(user, first, "Write specs");
    await pickScope(user, first, "Trigger runs");
    const date = localDate(30);
    fireEvent.change(within(first).getByLabelText("Expires on"), { target: { value: date } });
    await submitCreate(user, first);
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]).toStrictEqual({ name: "CI deploy", scopes: ["runs:trigger", "specs:write"], expiresAt: endOfLocalDay(date) });

    await user.click(await screen.findByRole("button", { name: "I've copied it" }));
    await waitFor(() => expect(screen.queryByRole("dialog", { name: "Token created" })).not.toBeInTheDocument());

    const second = await openCreateDialog(user);
    await fillName(user, second, "Docs bot");
    await pickScope(user, second, "Read specs");
    await submitCreate(user, second);
    await waitFor(() => expect(bodies).toHaveLength(2));
    expect(bodies[1]).toStrictEqual({ name: "Docs bot", scopes: ["specs:read"] });
    expect(bodies[1]).not.toHaveProperty("expiresAt");
  });

  it("today is accepted as expiry and sends the end of the local day", async () => {
    const user = userEvent.setup();
    signedIn();
    const bodies = acceptCreate();
    renderRoute(ROUTE);
    const dialog = await openCreateDialog(user);
    await fillName(user, dialog, "Deploy");
    await pickScope(user, dialog, "Trigger runs");
    fireEvent.change(within(dialog).getByLabelText("Expires on"), { target: { value: localDate(0) } });

    await submitCreate(user, dialog);
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]?.expiresAt).toBe(endOfLocalDay(localDate(0)));
  });

  it("server 400 errors are shown inline on the field, and the first one in form order is focused", async () => {
    const user = userEvent.setup();
    signedIn();
    // The server lists the expiry first. Focus still goes to the name, the first field in the form.
    server.use(
      http.post(TOKENS_PATH, () =>
        HttpResponse.json(
          {
            type: "about:blank",
            title: "Invalid",
            status: 400,
            code: "VALIDATION_FAILED",
            errors: [
              { field: "expiresAt", message: "Expiry must be in the future." },
              { field: "scopes[0]", message: "Pick a scope this org allows." },
              { field: "name", message: "Name is already used." },
            ],
          },
          { status: 400 },
        ),
      ),
    );
    renderRoute(ROUTE);
    const dialog = await openCreateDialog(user);
    await fillName(user, dialog, "CI deploy");
    await pickScope(user, dialog, "Trigger runs");
    fireEvent.change(within(dialog).getByLabelText("Expires on"), { target: { value: localDate(30) } });
    await submitCreate(user, dialog);

    const name = within(dialog).getByRole("textbox", { name: "Name" });
    await waitFor(() => expect(name).toHaveFocus());
    expect(name).toHaveAccessibleDescription("Name is already used.");
    expect(name).toHaveValue("CI deploy");
    expect(within(dialog).getByRole("group", { name: "Scopes" })).toHaveAccessibleDescription("Pick a scope this org allows.");
    expect(within(dialog).getByLabelText("Expires on")).toHaveAccessibleDescription(/Expiry must be in the future\./);
    expect(screen.getByRole("dialog", { name: "Create API token" })).toBeInTheDocument();
  });

  it("a detail-only 400 shows an alert in the dialog and keeps the input", async () => {
    const user = userEvent.setup();
    signedIn();
    server.use(
      http.post(TOKENS_PATH, () =>
        HttpResponse.json(
          { type: "about:blank", title: "Invalid", status: 400, code: "VALIDATION_FAILED", detail: "unknown scope: x" },
          { status: 400 },
        ),
      ),
    );
    renderRoute(ROUTE);
    const dialog = await openCreateDialog(user);
    await fillName(user, dialog, "CI deploy");
    await pickScope(user, dialog, "Trigger runs");
    await submitCreate(user, dialog);

    expect(await within(dialog).findByRole("alert")).toHaveTextContent("unknown scope: x");
    expect(screen.getByRole("dialog", { name: "Create API token" })).toBeInTheDocument();
    expect(within(dialog).getByRole("textbox", { name: "Name" })).toHaveValue("CI deploy");
  });

  it("a resubmit that fails validation or the date check clears the old server alert", async () => {
    const user = userEvent.setup();
    signedIn();
    server.use(
      http.post(TOKENS_PATH, () =>
        HttpResponse.json(
          { type: "about:blank", title: "Invalid", status: 400, code: "VALIDATION_FAILED", detail: "unknown scope: x" },
          { status: 400 },
        ),
      ),
    );
    renderRoute(ROUTE);
    const dialog = await openCreateDialog(user);
    const name = within(dialog).getByRole("textbox", { name: "Name" });
    await fillName(user, dialog, "CI deploy");
    await pickScope(user, dialog, "Trigger runs");
    await submitCreate(user, dialog);
    expect(await within(dialog).findByText("unknown scope: x")).toBeInTheDocument();

    // Client validation fails on the resubmit: the server's message is no longer current, so it goes.
    await user.clear(name);
    await submitCreate(user, dialog);
    expect(await within(dialog).findByText("Enter a name.")).toBeInTheDocument();
    expect(within(dialog).queryByText("unknown scope: x")).not.toBeInTheDocument();

    // The same for a date the browser could not read.
    await fillName(user, dialog, "CI deploy");
    await submitCreate(user, dialog);
    expect(await within(dialog).findByText("unknown scope: x")).toBeInTheDocument();
    Object.defineProperty(within(dialog).getByLabelText("Expires on"), "validity", {
      configurable: true,
      value: { badInput: true },
    });
    await submitCreate(user, dialog);
    expect(await within(dialog).findByText("Enter a valid date.")).toBeInTheDocument();
    expect(within(dialog).queryByText("unknown scope: x")).not.toBeInTheDocument();
  });

  it("a bad date with nothing else wrong moves focus to the date field", async () => {
    const user = userEvent.setup();
    signedIn();
    const bodies = acceptCreate();
    renderRoute(ROUTE);
    const dialog = await openCreateDialog(user);
    await fillName(user, dialog, "Deploy");
    await pickScope(user, dialog, "Trigger runs");
    const expiry = within(dialog).getByLabelText("Expires on");
    Object.defineProperty(expiry, "validity", { configurable: true, value: { badInput: true } });

    await submitCreate(user, dialog);
    expect(await within(dialog).findByText("Enter a valid date.")).toBeInTheDocument();
    await waitFor(() => expect(expiry).toHaveFocus());
    expect(bodies).toHaveLength(0);
  });

  it("a server error on scopes[0] focuses the first checkbox, and every checkbox is marked invalid", async () => {
    const user = userEvent.setup();
    signedIn();
    server.use(
      http.post(TOKENS_PATH, () =>
        HttpResponse.json(
          {
            type: "about:blank",
            title: "Invalid",
            status: 400,
            code: "VALIDATION_FAILED",
            errors: [{ field: "scopes[0]", message: "Pick a scope this org allows." }],
          },
          { status: 400 },
        ),
      ),
    );
    renderRoute(ROUTE);
    const dialog = await openCreateDialog(user);
    await fillName(user, dialog, "Deploy");
    await pickScope(user, dialog, "Read runs");
    await submitCreate(user, dialog);

    await waitFor(() => expect(within(dialog).getByRole("checkbox", { name: "Trigger runs" })).toHaveFocus());
    const boxes = within(dialog).getAllByRole("checkbox");
    expect(boxes).toHaveLength(5);
    for (const box of boxes) {
      expect(box).toHaveAttribute("aria-invalid", "true");
      expect(box).toHaveAccessibleDescription(/Pick a scope this org allows\./);
    }
  });

  it("the dialog cannot be dismissed while the request runs", async () => {
    const user = userEvent.setup();
    signedIn();
    let release: () => void = () => {};
    const gate = new Promise<void>((resolve) => {
      release = resolve;
    });
    let posts = 0;
    server.use(
      http.post(TOKENS_PATH, async () => {
        posts += 1;
        await gate;
        return HttpResponse.json(CREATED, { status: 201 });
      }),
    );
    renderRoute(ROUTE);
    const dialog = await openCreateDialog(user);
    await fillName(user, dialog, "Deploy");
    await pickScope(user, dialog, "Trigger runs");
    await submitCreate(user, dialog);
    await waitFor(() => expect(posts).toBe(1));

    await user.keyboard("{Escape}");
    expect(screen.getByRole("dialog", { name: "Create API token" })).toBeInTheDocument();
    expect(within(dialog).getByRole("button", { name: "Cancel" })).toBeDisabled();
    expect(within(dialog).queryByRole("button", { name: "Close" })).not.toBeInTheDocument();

    release();
    await screen.findByRole("dialog", { name: "Token created" });
    expect(posts).toBe(1);
  });

  it("cancelling from the empty-state button returns focus to that button", async () => {
    const user = userEvent.setup();
    signedIn();
    server.use(http.get(TOKENS_PATH, () => HttpResponse.json([])));
    renderRoute(ROUTE);
    await screen.findByRole("heading", { name: "No API tokens yet" });
    const opener = screen.getByRole("button", { name: "Create token" });
    const dialog = await openCreateDialog(user);

    await user.click(within(dialog).getByRole("button", { name: "Cancel" }));
    await waitFor(() => expect(opener).toHaveFocus());
  });

  it("a create made while offline still sends the request, and the dialog shows the failure and can be cancelled", async () => {
    const user = userEvent.setup();
    signedIn();
    let posts = 0;
    server.use(
      http.post(TOKENS_PATH, () => {
        posts += 1;
        return HttpResponse.error();
      }),
    );
    renderRoute(ROUTE);
    const dialog = await openCreateDialog(user);
    await fillName(user, dialog, "Deploy");
    await pickScope(user, dialog, "Trigger runs");
    onlineManager.setOnline(false);

    await submitCreate(user, dialog);
    expect(await within(dialog).findByRole("alert")).toHaveTextContent("Something went wrong. Try again.");
    expect(posts).toBe(1);
    const cancel = within(dialog).getByRole("button", { name: "Cancel" });
    expect(cancel).toBeEnabled();
    await user.click(cancel);
    await waitFor(() => expect(screen.queryByRole("dialog", { name: "Create API token" })).not.toBeInTheDocument());
  });

  it("submitting twice quickly sends one request", async () => {
    const user = userEvent.setup();
    signedIn();
    let release: () => void = () => {};
    const gate = new Promise<void>((resolve) => {
      release = resolve;
    });
    let posts = 0;
    server.use(
      http.post(TOKENS_PATH, async () => {
        posts += 1;
        await gate;
        return HttpResponse.json(CREATED, { status: 201 });
      }),
    );
    renderRoute(ROUTE);
    const dialog = await openCreateDialog(user);
    await fillName(user, dialog, "Deploy");
    await pickScope(user, dialog, "Trigger runs");
    const form = dialog.querySelector("form");
    if (form === null) throw new Error("the create form is missing");

    fireEvent.submit(form);
    fireEvent.submit(form);
    await waitFor(() => expect(posts).toBe(1));
    release();

    await screen.findByRole("dialog", { name: "Token created" });
    expect(posts).toBe(1);
  });

  it("cancelling returns focus to the button that opened the dialog", async () => {
    const user = userEvent.setup();
    signedIn();
    renderRoute(ROUTE);
    const opener = await screen.findByRole("button", { name: "Create token" });
    const dialog = await openCreateDialog(user);

    await user.click(within(dialog).getByRole("button", { name: "Cancel" }));
    await waitFor(() => expect(opener).toHaveFocus());
  });

  it("the copy dialog takes focus on create, and focus goes to the page heading after I've copied it", async () => {
    const user = userEvent.setup();
    signedIn();
    acceptCreate();
    renderRoute(ROUTE);
    const dialog = await openCreateDialog(user);
    await fillName(user, dialog, "Deploy");
    await pickScope(user, dialog, "Trigger runs");
    await submitCreate(user, dialog);

    const copy = await screen.findByRole("dialog", { name: "Token created" });
    // Radix returns focus to the opener in a timeout after the create dialog unmounts, so the check waits past it.
    await act(() => new Promise((resolve) => setTimeout(resolve, 20)));
    expect(copy.contains(document.activeElement)).toBe(true);
    await user.click(within(copy).getByRole("button", { name: "I've copied it" }));
    await waitFor(() => expect(screen.getByRole("heading", { name: "API tokens", level: 2 })).toHaveFocus());
  });

  it("create flow shows the token once, and reopening the list does not show it", async () => {
    const user = userEvent.setup();
    signedIn();
    // A stateful list: the create request adds the row, and the list reads it back.
    let rows: TokenResponse[] = [];
    server.use(
      http.get(TOKENS_PATH, () => HttpResponse.json(rows)),
      http.post(TOKENS_PATH, async ({ request }) => {
        const body = (await request.json()) as CreateTokenRequest;
        rows = [
          ...rows,
          {
            id: "t3",
            name: body.name,
            prefix: CREATED.prefix,
            scopes: body.scopes,
            createdBy: "octocat",
            createdAt: CREATED.createdAt,
            lastUsedAt: null,
            expiresAt: body.expiresAt ?? null,
          },
        ];
        return HttpResponse.json(CREATED, { status: 201 });
      }),
    );
    const router = renderRoute(ROUTE);
    const client = router.options.context.queryClient;

    expect(await screen.findByRole("heading", { name: "No API tokens yet" })).toBeInTheDocument();
    const dialog = await openCreateDialog(user);
    await fillName(user, dialog, "Deploy");
    await pickScope(user, dialog, "Trigger runs");
    await submitCreate(user, dialog);

    const copy = await screen.findByRole("dialog", { name: "Token created" });
    expect(within(copy).getByRole("textbox", { name: "Value" })).toHaveValue(NEW_TOKEN);
    await user.click(within(copy).getByRole("button", { name: "I've copied it" }));
    await waitFor(() => expect(screen.queryByRole("dialog", { name: "Token created" })).not.toBeInTheDocument());

    // Still on the page, before any navigation. The plaintext lives in no DOM, storage or cache once the copy dialog
    // has closed (R4). The mutation cache is empty only because the dialog reset the create mutation.
    await waitFor(() => expect(client.getMutationCache().getAll()).toHaveLength(0));
    const stored = [...Object.values(localStorage), ...Object.values(sessionStorage)].join("\n");
    const cached = JSON.stringify([
      client.getQueryCache().getAll().map((query) => query.state),
      client.getMutationCache().getAll().map((mutation) => mutation.state),
    ]);
    expect(document.body.innerHTML).not.toContain(NEW_TOKEN);
    expect(stored).not.toContain(NEW_TOKEN);
    expect(cached).not.toContain(NEW_TOKEN);

    // The list shows the new row at once, without leaving the page: the create request refreshed it.
    const listed = await screen.findByRole("table", { name: "API tokens" });
    expect(within(listed).getByText("Deploy")).toBeInTheDocument();
    expect(within(listed).getByText("ek_Qq11Ww22_…")).toBeInTheDocument();

    // Leave the page through the router, then come back: the list is read again, and it still has no token.
    await act(() => router.navigate({ to: "/orgs/$orgId/members", params: { orgId: "org1" } }));
    expect(await screen.findByRole("heading", { name: "Members", level: 1 })).toBeInTheDocument();
    expect(screen.queryByRole("heading", { name: "API tokens", level: 2 })).not.toBeInTheDocument();
    await act(() => router.navigate({ to: "/orgs/$orgId/settings/tokens", params: { orgId: "org1" } }));

    const table = await screen.findByRole("table", { name: "API tokens" });
    expect(within(table).getByText("Deploy")).toBeInTheDocument();
    expect(document.body.innerHTML).not.toContain(NEW_TOKEN);
  });
});

const TOKEN_PATH = "/api/v1/tokens/:tid";
const REVOKE_FAILED = "Could not revoke this token. Try again later.";

type Answer = "ok" | "fail";

/**
 * A stateful list for the revoke tests. The list reads back the rows the server still holds, and a DELETE removes its
 * row. `answer` decides each DELETE and may hold it open. `deletes` records every token id that was asked for, and
 * `listReads` counts the list requests.
 */
function serveTokens(answer: (tid: string) => Promise<Answer> | Answer = () => "ok", initial: TokenResponse[] = tokens) {
  let rows = [...initial];
  const deletes: string[] = [];
  let reads = 0;
  server.use(
    http.get(TOKENS_PATH, () => {
      reads += 1;
      return HttpResponse.json(rows);
    }),
    http.delete(TOKEN_PATH, async ({ params }) => {
      const tid = String(params.tid);
      deletes.push(tid);
      if ((await answer(tid)) === "fail") {
        return HttpResponse.json(
          { type: "about:blank", title: "Server error", status: 500, code: "INTERNAL", detail: REVOKE_FAILED },
          { status: 500 },
        );
      }
      rows = rows.filter((row) => row.id !== tid);
      return new HttpResponse(null, { status: 204 });
    }),
  );
  return { deletes, listReads: () => reads };
}

/** A DELETE answer the test releases by hand. */
function holdAnswer(): { answer: Promise<Answer>; release: (outcome: Answer) => void } {
  let release: (outcome: Answer) => void = () => {};
  const answer = new Promise<Answer>((resolve) => {
    release = resolve;
  });
  return { answer, release: (outcome) => release(outcome) };
}

/** Clicks the row's Revoke button, then confirms in the dialog. */
async function revokeFrom(user: User, container: HTMLElement, name: string) {
  await user.click(within(container).getByRole("button", { name: `Revoke ${name}` }));
  const dialog = await screen.findByRole("dialog", { name: `Revoke ${name}?` });
  await user.click(within(dialog).getByRole("button", { name: "Revoke token" }));
}

describe("revoke API token", () => {
  it("revoke asks for confirmation before calling DELETE", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serveTokens();
    renderRoute(ROUTE);
    const table = await screen.findByRole("table", { name: "API tokens" });

    await user.click(within(rowWith(table, "CI deploy")).getByRole("button", { name: "Revoke CI deploy" }));
    const dialog = await screen.findByRole("dialog", { name: "Revoke CI deploy?" });
    expect(dialog).toHaveTextContent("Anything that uses this token stops working immediately.");
    expect(dialog).toHaveTextContent("This cannot be undone.");
    expect(within(dialog).getByRole("button", { name: "Revoke token" })).toBeInTheDocument();

    expect(store.deletes).toHaveLength(0);
    expect(within(table).getByText("CI deploy")).toBeInTheDocument();
  });

  it("cancel leaves the token in place, and focus returns to its Revoke button", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serveTokens();
    renderRoute(ROUTE);
    const table = await screen.findByRole("table", { name: "API tokens" });
    await user.click(within(table).getByRole("button", { name: "Revoke CI deploy" }));
    const dialog = await screen.findByRole("dialog", { name: "Revoke CI deploy?" });

    await user.click(within(dialog).getByRole("button", { name: "Cancel" }));
    await waitFor(() => expect(screen.queryByRole("dialog", { name: "Revoke CI deploy?" })).not.toBeInTheDocument());
    await waitFor(() => expect(within(table).getByRole("button", { name: "Revoke CI deploy" })).toHaveFocus());
    expect(store.deletes).toHaveLength(0);
    expect(within(table).getByText("CI deploy")).toBeInTheDocument();
  });

  it("confirming removes the row before the server answers, then shows a toast", async () => {
    const user = userEvent.setup();
    signedIn();
    const held = holdAnswer();
    const store = serveTokens(() => held.answer);
    renderRoute(ROUTE);
    const table = await screen.findByRole("table", { name: "API tokens" });

    await revokeFrom(user, table, "CI deploy");
    await waitFor(() => expect(within(table).queryByText("CI deploy")).not.toBeInTheDocument());
    // The DELETE is still open here: the row is gone on the page's word, not the server's.
    expect(store.deletes).toEqual(["t1"]);
    expect(within(table).getByText("Docs bot")).toBeInTheDocument();

    held.release("ok");
    expect(await screen.findByText("Token revoked")).toBeInTheDocument();
    await waitFor(() => expect(within(table).queryByText("CI deploy")).not.toBeInTheDocument());
    expect(within(table).getByText("Docs bot")).toBeInTheDocument();
  });

  it("after a confirmed revoke, focus goes to the page heading, because the row has gone", async () => {
    const user = userEvent.setup();
    signedIn();
    serveTokens();
    renderRoute(ROUTE);
    const table = await screen.findByRole("table", { name: "API tokens" });

    await revokeFrom(user, table, "CI deploy");
    await waitFor(() => expect(screen.getByRole("heading", { name: "API tokens", level: 2 })).toHaveFocus());
  });

  it("a failed revoke restores the row and toasts the server's message", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serveTokens(() => "fail");
    renderRoute(ROUTE);
    const table = await screen.findByRole("table", { name: "API tokens" });

    await revokeFrom(user, table, "CI deploy");
    expect(await screen.findByText(REVOKE_FAILED)).toBeInTheDocument();
    await waitFor(() => expect(within(table).getByText("CI deploy")).toBeInTheDocument());
    expect(within(table).getByText("Docs bot")).toBeInTheDocument();
    expect(store.deletes).toEqual(["t1"]);
    expect(screen.queryByText("Token revoked")).not.toBeInTheDocument();
  });

  it("the toast still shows when the page is left before the server answers", async () => {
    const user = userEvent.setup();
    signedIn();
    const held = holdAnswer();
    serveTokens(() => held.answer);
    const router = renderRoute(ROUTE);
    const table = await screen.findByRole("table", { name: "API tokens" });
    await revokeFrom(user, table, "CI deploy");

    await act(() => router.navigate({ to: "/orgs/$orgId/members", params: { orgId: "org1" } }));
    await screen.findByRole("heading", { name: "Members", level: 1 });
    held.release("ok");
    expect(await screen.findByText("Token revoked")).toBeInTheDocument();
  });

  it("the phone card has its own Revoke button, which asks first and then removes the card", async () => {
    stubViewport(375);
    const user = userEvent.setup();
    signedIn();
    const store = serveTokens();
    renderRoute(ROUTE);
    const list = await screen.findByRole("list", { name: "API tokens" });

    await user.click(within(cardWith(list, "Docs bot")).getByRole("button", { name: "Revoke Docs bot" }));
    const dialog = await screen.findByRole("dialog", { name: "Revoke Docs bot?" });
    expect(store.deletes).toHaveLength(0);

    await user.click(within(dialog).getByRole("button", { name: "Revoke token" }));
    await waitFor(() => expect(within(list).queryByText("Docs bot")).not.toBeInTheDocument());
    expect(store.deletes).toEqual(["t2"]);
    expect(await screen.findByText("Token revoked")).toBeInTheDocument();
    expect(within(list).getByText("CI deploy")).toBeInTheDocument();
  });

  it("two revokes close together, one of which fails: the revoked token stays gone and only the failed one comes back", async () => {
    const user = userEvent.setup();
    signedIn();
    // Docs bot is revoked first and its DELETE is held. CI deploy is revoked second, and its DELETE is held too.
    const docs = holdAnswer();
    const ci = holdAnswer();
    const store = serveTokens((tid) => (tid === "t2" ? docs.answer : ci.answer));
    renderRoute(ROUTE);
    const table = await screen.findByRole("table", { name: "API tokens" });

    // Both rows are gone, so the page shows its empty state. The checks read the page, not the table node from above.
    await revokeFrom(user, table, "Docs bot");
    await revokeFrom(user, table, "CI deploy");
    await waitFor(() => expect(screen.queryByText("Docs bot")).not.toBeInTheDocument());
    expect(screen.queryByText("CI deploy")).not.toBeInTheDocument();

    const readsBeforeFirst = store.listReads();
    // The first revoke fails. Only its own row comes back. CI deploy is still gone: its revoke has not finished.
    docs.release("fail");
    expect(await screen.findByText(REVOKE_FAILED)).toBeInTheDocument();
    await waitFor(() => expect(screen.getByText("Docs bot")).toBeInTheDocument());
    expect(screen.queryByText("CI deploy")).not.toBeInTheDocument();
    // The first revoke has settled, but the second is still in flight, so the list is not read again.
    await act(() => new Promise((resolve) => setTimeout(resolve, 50)));
    const readsAfterFirst = store.listReads();
    expect(readsAfterFirst).toBe(readsBeforeFirst);

    // The second revoke succeeds. The list is read again and shows the server's state: Docs bot is still there.
    ci.release("ok");
    expect(await screen.findByText("Token revoked")).toBeInTheDocument();
    await waitFor(() => expect(store.deletes).toEqual(["t2", "t1"]));
    await waitFor(() => expect(screen.queryByText("CI deploy")).not.toBeInTheDocument());
    expect(screen.getByText("Docs bot")).toBeInTheDocument();
    await waitFor(() => expect(store.listReads()).toBe(readsAfterFirst + 1));
    await act(() => new Promise((resolve) => setTimeout(resolve, 50)));
    expect(store.listReads()).toBe(readsAfterFirst + 1);
  });

  it("a row whose revoke is still pending does not come back when the page is left and reopened, or when another revoke settles", async () => {
    const user = userEvent.setup();
    signedIn();
    const first = holdAnswer();
    const store = serveTokens((tid) => (tid === "t1" ? first.answer : "ok"));
    const router = renderRoute(ROUTE);
    const table = await screen.findByRole("table", { name: "API tokens" });

    // CI deploy's DELETE is held open. Then leave the page and come back: the list is read again, and the server
    // still lists CI deploy, but its revoke is pending, so it stays hidden.
    await revokeFrom(user, table, "CI deploy");
    await act(() => router.navigate({ to: "/orgs/$orgId/members", params: { orgId: "org1" } }));
    await screen.findByRole("heading", { name: "Members", level: 1 });
    await act(() => router.navigate({ to: "/orgs/$orgId/settings/tokens", params: { orgId: "org1" } }));
    const back = await screen.findByRole("table", { name: "API tokens" });
    await waitFor(() => expect(store.listReads()).toBeGreaterThanOrEqual(2));
    await act(() => new Promise((resolve) => setTimeout(resolve, 50)));
    expect(within(back).queryByText("CI deploy")).not.toBeInTheDocument();
    expect(within(back).getByText("Docs bot")).toBeInTheDocument();

    // Docs bot is revoked and settles while CI deploy is still pending: the list is not read again, and CI deploy
    // does not reappear.
    const readsBeforeSecond = store.listReads();
    await revokeFrom(user, back, "Docs bot");
    expect(await screen.findByText("Token revoked")).toBeInTheDocument();
    await act(() => new Promise((resolve) => setTimeout(resolve, 50)));
    expect(store.listReads()).toBe(readsBeforeSecond);
    expect(screen.queryByText("CI deploy")).not.toBeInTheDocument();
    expect(screen.queryByText("Docs bot")).not.toBeInTheDocument();

    // CI deploy's revoke succeeds: the list is read once, and shows the server's state.
    first.release("ok");
    await waitFor(() => expect(screen.getAllByText("Token revoked")).toHaveLength(2));
    await waitFor(() => expect(store.listReads()).toBe(readsBeforeSecond + 1));
    await act(() => new Promise((resolve) => setTimeout(resolve, 50)));
    expect(store.listReads()).toBe(readsBeforeSecond + 1);
    expect(await screen.findByRole("heading", { name: "No API tokens yet" })).toBeInTheDocument();
  });

  it("a list read that started before a revoke finished cannot bring the revoked row back", async () => {
    const user = userEvent.setup();
    signedIn();
    const first = holdAnswer();
    const second = holdAnswer();
    serveTokens((tid) => (tid === "t1" ? first.answer : second.answer));
    const router = renderRoute(ROUTE);
    const table = await screen.findByRole("table", { name: "API tokens" });
    await revokeFrom(user, table, "Docs bot");
    await revokeFrom(user, table, "CI deploy");

    // Coming back to the page starts a read that sees both tokens and is held on the way.
    const staleRead = holdAnswer();
    let staleReads = 0;
    server.use(
      http.get(
        TOKENS_PATH,
        async () => {
          staleReads += 1;
          await staleRead.answer;
          return HttpResponse.json(tokens);
        },
        { once: true },
      ),
    );
    await act(() => router.navigate({ to: "/orgs/$orgId/members", params: { orgId: "org1" } }));
    await screen.findByRole("heading", { name: "Members", level: 1 });
    await act(() => router.navigate({ to: "/orgs/$orgId/settings/tokens", params: { orgId: "org1" } }));
    await waitFor(() => expect(staleReads).toBe(1));

    // CI deploy's revoke succeeds, and then the old read lands. Docs bot's revoke is still in flight.
    first.release("ok");
    expect(await screen.findByText("Token revoked")).toBeInTheDocument();
    staleRead.release("ok");
    await act(() => new Promise((resolve) => setTimeout(resolve, 50)));
    expect(screen.queryByText("CI deploy")).not.toBeInTheDocument();
    expect(screen.queryByText("Docs bot")).not.toBeInTheDocument();

    second.release("ok");
    await waitFor(() => expect(screen.getAllByText("Token revoked")).toHaveLength(2));
    expect(await screen.findByRole("heading", { name: "No API tokens yet" })).toBeInTheDocument();
  });

  it("the revoke dialog names the token by its prefix too, so two tokens with the same name are told apart", async () => {
    const user = userEvent.setup();
    signedIn();
    const twin = { name: "CI deploy", scopes: ["runs:trigger"], createdBy: "octocat", createdAt: "2026-11-01T10:00:00Z", lastUsedAt: null, expiresAt: null };
    const twins: TokenResponse[] = [
      { ...twin, id: "t1", prefix: "Ab12Cd34" },
      { ...twin, id: "t4", prefix: "Mn45Op67" },
    ];
    const store = serveTokens(() => "ok", twins);
    renderRoute(ROUTE);
    const table = await screen.findByRole("table", { name: "API tokens" });

    await user.click(within(rowWith(table, "ek_Mn45Op67_…")).getByRole("button", { name: "Revoke CI deploy" }));
    const dialog = await screen.findByRole("dialog", { name: "Revoke CI deploy?" });
    expect(within(dialog).getByText("ek_Mn45Op67_…")).toBeInTheDocument();
    expect(dialog).not.toHaveTextContent("ek_Ab12Cd34_…");

    await user.click(within(dialog).getByRole("button", { name: "Revoke token" }));
    await waitFor(() => expect(store.deletes).toEqual(["t4"]));
    expect(await screen.findByText("Token revoked")).toBeInTheDocument();
    await waitFor(() => expect(within(table).queryByText("ek_Mn45Op67_…")).not.toBeInTheDocument());
    expect(within(table).getByText("ek_Ab12Cd34_…")).toBeInTheDocument();
  });

  it("a revoke made while offline still sends the DELETE, and a failure puts the row back", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serveTokens();
    // The network is down: the request fails. The DELETE must still be sent, so the failure is real.
    server.use(
      http.delete(TOKEN_PATH, ({ params }) => {
        store.deletes.push(String(params.tid));
        return HttpResponse.error();
      }),
    );
    renderRoute(ROUTE);
    const table = await screen.findByRole("table", { name: "API tokens" });
    onlineManager.setOnline(false);

    await revokeFrom(user, table, "CI deploy");
    expect(await screen.findByText("Something went wrong. Try again.")).toBeInTheDocument();
    expect(store.deletes).toEqual(["t1"]);
    await waitFor(() => expect(within(table).getByText("CI deploy")).toBeInTheDocument());
  });
});
