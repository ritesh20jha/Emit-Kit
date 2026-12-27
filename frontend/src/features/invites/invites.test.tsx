import { act, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { afterEach, beforeEach, describe, expect, test, vi } from "vitest";
import type { components } from "@/lib/api/generated/schema";
import { resetLoginRedirectForTests } from "@/lib/api/client";
import type { FeatureFlag } from "@/lib/features";
import { defaultMe } from "@/test/msw/handlers/me";
import { orgHandlers } from "@/test/msw/handlers/org";
import { server } from "@/test/msw/server";
import { renderRoute } from "@/test/renderRoute";
import { stubRadixSelectApis, stubWidth } from "@/test/spec-source-dom";
import { toast } from "@/ui";

type Invite = components["schemas"]["InviteResponse"];
type MeResponse = components["schemas"]["MeResponse"];
type Role = components["schemas"]["Role"];

const PAGE = "/orgs/org1/settings/invites";
const ME_PATH = "/api/v1/me";
const LIST_PATH = "/api/v1/orgs/:orgId/invites";
const MEMBERS_PATH = "/api/v1/orgs/:orgId/members";
const RESEND_PATH = "/api/v1/invites/:iid/resend";
const CANCEL_PATH = "/api/v1/invites/:iid";

const pending: Invite = {
  id: "i1",
  email: "ada@example.test",
  role: "EDITOR",
  invitedByLogin: "octocat",
  createdAt: "2026-12-20T09:00:00Z",
  expiresAt: "2027-01-10T09:00:00Z",
  expired: false,
};
const lapsed: Invite = {
  id: "i2",
  email: "grace@example.test",
  role: "VIEWER",
  invitedByLogin: "octocat",
  createdAt: "2026-11-01T09:00:00Z",
  expiresAt: "2026-12-01T09:00:00Z",
  expired: true,
};

/** What the page sent, in order, so a test can check the wire. */
type Sent = { action: "create" | "resend" | "cancel"; id?: string; body?: unknown };

/** A stateful fake of the invite endpoints: a create adds a row, a cancel removes one, and reads return the rows. */
function serveInvites(initial: Invite[]) {
  const store = { rows: initial, reads: 0, sent: [] as Sent[] };
  server.use(
    http.get(LIST_PATH, () => {
      store.reads += 1;
      return HttpResponse.json(store.rows);
    }),
    http.post(LIST_PATH, async ({ request }) => {
      const body = (await request.json()) as { email: string; role: Role };
      store.sent.push({ action: "create", body });
      const invite: Invite = { ...pending, id: "i3", email: body.email, role: body.role };
      store.rows = [...store.rows, invite];
      return HttpResponse.json(invite, { status: 201 });
    }),
    http.post(RESEND_PATH, ({ params }) => {
      store.sent.push({ action: "resend", id: String(params.iid) });
      return HttpResponse.json(store.rows.find((row) => row.id === params.iid));
    }),
    http.delete(CANCEL_PATH, ({ params }) => {
      store.sent.push({ action: "cancel", id: String(params.iid) });
      store.rows = store.rows.filter((row) => row.id !== params.iid);
      return new HttpResponse(null, { status: 204 });
    }),
  );
  return store;
}

/** A problem body, as the API answers a failed request. */
function problem(status: number, code: string, detail: string, extra: Record<string, unknown> = {}) {
  return HttpResponse.json({ type: "about:blank", title: "Error", status, code, detail, ...extra }, { status });
}

/** The signed-in user, in org1 with `role` and the `features` on. */
function signedIn(role: Role = "ADMIN", features: FeatureFlag[] = ["INVITES"]) {
  const me: MeResponse = {
    ...defaultMe,
    orgs: [{ orgId: "org1", name: "Acme", slug: "acme", isPersonal: false, role }],
    features,
  };
  server.use(http.get(ME_PATH, () => HttpResponse.json(me)));
}

/** The table row that holds `text`. */
function rowWith(table: HTMLElement, text: string): HTMLElement {
  const row = within(table).getByText(text).closest("tr");
  if (row === null) throw new Error(`no table row holds ${text}`);
  return row;
}

/** Opens the invite dialog from the section header, then returns it. */
async function openInviteDialog(user: ReturnType<typeof userEvent.setup>) {
  await user.click(await screen.findByRole("button", { name: "Invite" }));
  return screen.findByRole("dialog", { name: "Invite a member" });
}

// Radix Select measures and captures pointers, which jsdom does not implement.
stubRadixSelectApis();

let consoleSpies: ReturnType<typeof vi.spyOn>[] = [];

beforeEach(() => {
  stubWidth(true);
  consoleSpies = [vi.spyOn(console, "error"), vi.spyOn(console, "warn")];
  server.use(
    http.get(MEMBERS_PATH, () =>
      HttpResponse.json([
        { userId: "u1", login: "octocat", name: null, avatarUrl: "https://example.test/o.png", role: "ADMIN", roleSource: "SYNC" },
        { userId: "u2", login: "hubot", name: null, avatarUrl: "https://example.test/h.png", role: "EDITOR", roleSource: "MANUAL" },
      ]),
    ),
  );
});

afterEach(() => {
  // A test must not leave React or library warnings behind.
  for (const spy of consoleSpies) {
    expect(spy).not.toHaveBeenCalled();
    spy.mockRestore();
  }
  toast.dismiss();
});

describe("invites settings page", () => {
  test("pending list shows email, role, expires and actions", async () => {
    signedIn();
    serveInvites([pending]);
    renderRoute(PAGE);

    // The first render of the app router in a file is slow to start, so it gets more than findBy's 1 s default.
    const table = await screen.findByRole("table", { name: "Pending invites" }, { timeout: 4000 });
    const row = rowWith(table, "ada@example.test");
    expect(within(row).getByText("EDITOR")).toBeInTheDocument();
    expect(within(row).getByText("Jan 10, 2027")).toBeInTheDocument();
    expect(within(row).getByRole("button", { name: "Resend invite to ada@example.test" })).toBeEnabled();
    expect(within(row).getByRole("button", { name: "Cancel invite to ada@example.test" })).toBeEnabled();
  });

  test("narrow screens list each invite as a card with the same actions", async () => {
    stubWidth(false);
    signedIn();
    serveInvites([pending]);
    renderRoute(PAGE);

    const list = await screen.findByRole("list", { name: "Pending invites" });
    expect(within(list).getByText("Jan 10, 2027")).toBeInTheDocument();
    expect(within(list).getByRole("button", { name: "Resend invite to ada@example.test" })).toBeInTheDocument();
    expect(within(list).getByRole("button", { name: "Cancel invite to ada@example.test" })).toBeInTheDocument();
  });

  test("expired invite shows Expired and a resend action", async () => {
    signedIn();
    serveInvites([lapsed]);
    renderRoute(PAGE);

    const table = await screen.findByRole("table", { name: "Pending invites" });
    const row = rowWith(table, "grace@example.test");
    expect(within(row).getByText("Expired")).toBeInTheDocument();
    expect(within(row).getByRole("button", { name: "Resend invite to grace@example.test" })).toBeEnabled();
  });

  test("empty list shows the invite call to action", async () => {
    const user = userEvent.setup();
    signedIn();
    serveInvites([]);
    renderRoute(PAGE);

    expect(await screen.findByRole("heading", { name: "No pending invites" })).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Invite someone" }));
    expect(await screen.findByRole("dialog", { name: "Invite a member" })).toBeInTheDocument();
  });

  test("list error shows ErrorState with retry", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serveInvites([pending]);
    let failing = true;
    server.use(
      http.get(LIST_PATH, () => {
        store.reads += 1;
        return failing ? problem(500, "INTERNAL", "Could not load the invites.") : HttpResponse.json(store.rows);
      }),
    );
    renderRoute(PAGE);

    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent("Could not load the invites.");
    failing = false;
    await user.click(within(alert).getByRole("button", { name: "Retry" }));
    expect(await screen.findByText("ada@example.test")).toBeInTheDocument();
    expect(store.reads).toBe(2);
  });

  test("editor sees NoAccessState", async () => {
    signedIn("EDITOR");
    const store = serveInvites([pending]);
    renderRoute(PAGE);

    expect(await screen.findByText("You need admin access to manage invites. Ask an org admin.")).toBeInTheDocument();
    expect(await screen.findByText("Org admins: octocat")).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Invite" })).not.toBeInTheDocument();
    expect(store.reads).toBe(0);
  });

  test("invite dialog sends email and role and closes on success", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serveInvites([pending]);
    renderRoute(PAGE);

    const dialog = await openInviteDialog(user);
    await user.type(within(dialog).getByLabelText("Email"), "new@example.test");
    await user.click(within(dialog).getByRole("combobox", { name: "Role" }));
    await user.click(await screen.findByRole("option", { name: "ADMIN" }));
    await user.click(within(dialog).getByRole("button", { name: "Send invite" }));

    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
    expect(store.sent).toEqual([{ action: "create", body: { email: "new@example.test", role: "ADMIN" } }]);
    expect(await screen.findByText("new@example.test")).toBeInTheDocument();
    expect(await screen.findByText("Invite sent to new@example.test")).toBeInTheDocument();
  });

  test("duplicate email shows the 409 message inline on the email field", async () => {
    const user = userEvent.setup();
    signedIn();
    serveInvites([pending]);
    server.use(
      http.post(LIST_PATH, () => problem(409, "CONFLICT", "A pending invite already exists for this email.")),
    );
    renderRoute(PAGE);

    const dialog = await openInviteDialog(user);
    const email = within(dialog).getByLabelText("Email");
    await user.type(email, "ada@example.test");
    await user.click(within(dialog).getByRole("button", { name: "Send invite" }));

    expect(await within(dialog).findByText("A pending invite already exists for this email.")).toBeInTheDocument();
    expect(email).toHaveAttribute("aria-invalid", "true");
    expect(email).toHaveFocus();
    expect(screen.getByRole("dialog", { name: "Invite a member" })).toBeInTheDocument();
  });

  test("resend shows a toast; cancel asks for confirmation first", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serveInvites([pending]);
    renderRoute(PAGE);

    await user.click(await screen.findByRole("button", { name: "Resend invite to ada@example.test" }));
    expect(await screen.findByText("Invite resent to ada@example.test")).toBeInTheDocument();
    expect(store.sent).toEqual([{ action: "resend", id: "i1" }]);

    await user.click(screen.getByRole("button", { name: "Cancel invite to ada@example.test" }));
    const confirm = await screen.findByRole("dialog", { name: "Cancel invite to ada@example.test?" });
    expect(store.sent).toHaveLength(1);

    await user.click(within(confirm).getByRole("button", { name: "Cancel invite" }));
    await waitFor(() => expect(store.sent).toHaveLength(2));
    expect(store.sent[1]).toEqual({ action: "cancel", id: "i1" });
    expect(await screen.findByText("Invite cancelled")).toBeInTheDocument();
    expect(await screen.findByRole("heading", { name: "No pending invites" })).toBeInTheDocument();
  });

  test("closing the cancel dialog returns focus to its row; a confirmed cancel returns it to Invite", async () => {
    const user = userEvent.setup();
    signedIn();
    serveInvites([pending]);
    renderRoute(PAGE);

    // Escape dismisses: focus goes back to the row's Cancel button, which is still on screen.
    await user.click(await screen.findByRole("button", { name: "Cancel invite to ada@example.test" }));
    await screen.findByRole("dialog", { name: "Cancel invite to ada@example.test?" });
    await user.keyboard("{Escape}");
    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
    expect(screen.getByRole("button", { name: "Cancel invite to ada@example.test" })).toHaveFocus();

    // A confirmed cancel removes the row, so focus goes to the page's Invite button.
    await user.click(screen.getByRole("button", { name: "Cancel invite to ada@example.test" }));
    const confirm = await screen.findByRole("dialog", { name: "Cancel invite to ada@example.test?" });
    await user.click(within(confirm).getByRole("button", { name: "Cancel invite" }));
    expect(await screen.findByRole("heading", { name: "No pending invites" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Invite" })).toHaveFocus();
  });

  test("dismissing after the row is gone sends focus to Invite, not the body", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serveInvites([pending]);
    // The invite was accepted meanwhile: the cancel answers 409, and the refetched list no longer has the row.
    server.use(
      http.delete(CANCEL_PATH, () => {
        store.rows = [];
        return problem(409, "CONFLICT", "The invite was already accepted.");
      }),
    );
    renderRoute(PAGE);

    await user.click(await screen.findByRole("button", { name: "Cancel invite to ada@example.test" }));
    const confirm = await screen.findByRole("dialog", { name: "Cancel invite to ada@example.test?" });
    await user.click(within(confirm).getByRole("button", { name: "Cancel invite" }));
    expect(await within(confirm).findByText("The invite was already accepted.")).toBeInTheDocument();
    // The open dialog hides the page from role queries, so the refetched list is read by its text.
    expect(await screen.findByText("No pending invites")).toBeInTheDocument();

    await user.click(within(confirm).getByRole("button", { name: "Keep invite" }));
    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
    expect(screen.getByRole("button", { name: "Invite" })).toHaveFocus();
  });

  test("resend of an accepted invite is hidden (list only has pending)", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serveInvites([pending]);
    // Accepted elsewhere since the list was read: the resend is refused, and the list no longer has the invite.
    server.use(
      http.post(RESEND_PATH, () => {
        store.rows = [];
        return problem(410, "GONE", "This invite was already accepted.");
      }),
    );
    renderRoute(PAGE);

    await user.click(await screen.findByRole("button", { name: "Resend invite to ada@example.test" }));
    expect(await screen.findByText("This invite was already accepted.")).toBeInTheDocument();
    expect(await screen.findByRole("heading", { name: "No pending invites" })).toBeInTheDocument();
    expect(screen.queryByText("ada@example.test")).not.toBeInTheDocument();
  });

  test("resend is busy (aria-disabled, not disabled) while its request is in flight", async () => {
    const user = userEvent.setup();
    signedIn();
    serveInvites([pending]);
    let release: () => void = () => {};
    const gate = new Promise<void>((resolve) => {
      release = resolve;
    });
    server.use(
      http.post(RESEND_PATH, async () => {
        await gate;
        return HttpResponse.json(pending);
      }),
    );
    renderRoute(PAGE);

    const resend = await screen.findByRole("button", { name: "Resend invite to ada@example.test" });
    await user.click(resend);
    await waitFor(() => expect(screen.getByRole("button", { name: "Resend invite to ada@example.test" })).toHaveAttribute("aria-disabled", "true"));
    release();
    await waitFor(() => expect(screen.getByRole("button", { name: "Resend invite to ada@example.test" })).not.toHaveAttribute("aria-disabled"));
  });

  test("two rows resend independently: the first stays busy, and its outcome still reaches the user", async () => {
    const user = userEvent.setup();
    signedIn();
    const second: Invite = { ...pending, id: "i4", email: "linus@example.test" };
    const store = serveInvites([pending, second]);
    // The first row's resend waits until the test fails it. The second row's resend answers at once.
    let failFirst: () => void = () => {};
    const gate = new Promise<void>((resolve) => {
      failFirst = resolve;
    });
    server.use(
      http.post(RESEND_PATH, async ({ params }) => {
        store.sent.push({ action: "resend", id: String(params.iid) });
        if (params.iid !== "i1") return HttpResponse.json(second);
        await gate;
        return problem(500, "INTERNAL", "The invite could not be resent.");
      }),
    );
    renderRoute(PAGE);

    await user.click(await screen.findByRole("button", { name: "Resend invite to ada@example.test" }));
    await user.click(screen.getByRole("button", { name: "Resend invite to linus@example.test" }));
    expect(await screen.findByText("Invite resent to linus@example.test")).toBeInTheDocument();

    // The first row is still busy: aria-disabled (focus kept), and a second click sends nothing.
    const busy = screen.getByRole("button", { name: "Resend invite to ada@example.test" });
    expect(busy).toHaveAttribute("aria-disabled", "true");
    await user.click(busy);
    expect(store.sent.filter((sent) => sent.id === "i1")).toHaveLength(1);

    // Its failure still reaches the user, even though another row was resent after it.
    failFirst();
    expect(await screen.findByText("The invite could not be resent.")).toBeInTheDocument();
    expect(store.sent.filter((sent) => sent.id === "i1")).toHaveLength(1);
  });

  test("cancel failure is shown in the confirm dialog", async () => {
    const user = userEvent.setup();
    signedIn();
    serveInvites([pending]);
    server.use(http.delete(CANCEL_PATH, () => problem(500, "INTERNAL", "The invite could not be cancelled.")));
    renderRoute(PAGE);

    await user.click(await screen.findByRole("button", { name: "Cancel invite to ada@example.test" }));
    const confirm = await screen.findByRole("dialog", { name: "Cancel invite to ada@example.test?" });
    await user.click(within(confirm).getByRole("button", { name: "Cancel invite" }));

    expect(await within(confirm).findByText("The invite could not be cancelled.")).toBeInTheDocument();
    expect(screen.getByRole("dialog", { name: "Cancel invite to ada@example.test?" })).toBeInTheDocument();
    expect(screen.queryByText("Invite cancelled")).not.toBeInTheDocument();
  });

  test("a non-409 create failure shows the alert and keeps the input", async () => {
    const user = userEvent.setup();
    signedIn();
    serveInvites([pending]);
    server.use(http.post(LIST_PATH, () => problem(500, "INTERNAL", "The invite could not be sent.")));
    renderRoute(PAGE);

    const dialog = await openInviteDialog(user);
    await user.type(within(dialog).getByLabelText("Email"), "new@example.test");
    await user.click(within(dialog).getByRole("button", { name: "Send invite" }));

    expect(await within(dialog).findByRole("alert")).toHaveTextContent("The invite could not be sent.");
    expect(within(dialog).getByLabelText("Email")).toHaveValue("new@example.test");
  });

  test("an invalid email is refused client-side with no POST", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serveInvites([pending]);
    renderRoute(PAGE);

    const dialog = await openInviteDialog(user);
    await user.type(within(dialog).getByLabelText("Email"), "not-an-email");
    await user.click(within(dialog).getByRole("button", { name: "Send invite" }));

    expect(await within(dialog).findByText("Enter a valid email address.")).toBeInTheDocument();
    expect(store.sent).toEqual([]);
  });

  test("a forbidden list shows NoAccessState, not a retry", async () => {
    signedIn();
    serveInvites([pending]);
    server.use(http.get(LIST_PATH, () => problem(403, "FORBIDDEN", "Not allowed.")));
    renderRoute(PAGE);

    expect(await screen.findByText("You need admin access to manage invites. Ask an org admin.")).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Retry" })).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Invite" })).not.toBeInTheDocument();
  });

  test("flag off shows the not-available state and makes no invites request", async () => {
    signedIn("ADMIN", []);
    const store = serveInvites([pending]);
    renderRoute(PAGE);

    expect(await screen.findByRole("heading", { name: "Invites are not available for this organization." })).toBeInTheDocument();
    expect(store.reads).toBe(0);
  });
});

const ACCEPT_PATH = "/api/v1/invites/:token/accept";
const INVITE_PAGE = "/invite/tok-abc";
const SIGN_IN = "/oauth2/authorization/github?next=%2Finvite%2Ftok-abc";
const ACCEPT_BUTTON = { name: "Accept invite" };
const ORG1_MEMBERSHIP = { orgId: "org1", name: "Acme", slug: "acme", isPersonal: false, role: "EDITOR" as const };

/** A signed-in visitor who is not yet in org1. `failAfterJoin` makes /me fail once the accept has gone through. */
function signedInVisitor({ failAfterJoin = false } = {}) {
  const store = { member: false };
  server.use(
    http.get(ME_PATH, () => {
      if (store.member && failAfterJoin) return problem(500, "INTERNAL", "Could not load your account.");
      return HttpResponse.json({ ...defaultMe, orgs: store.member ? [ORG1_MEMBERSHIP] : [] });
    }),
  );
  return store;
}

/** Serves the accept endpoint. Each POST is counted and answered by `answer`. */
function serveAccept(answer: () => Response | Promise<Response>) {
  const calls = { count: 0 };
  server.use(
    http.post(ACCEPT_PATH, () => {
      calls.count += 1;
      return answer();
    }),
  );
  return calls;
}

const joinedOrg1 = () => HttpResponse.json({ orgId: "org1", role: "EDITOR" });

/** The org landing page's requests, so a test can follow the redirect after accept. */
function landOnOrg() {
  server.use(...orgHandlers);
}

/** Points the page at `path` and replaces window.location with a settable stand-in, so a redirect shows up in href. */
function stubLocationAt(path: string) {
  window.history.pushState({}, "", path);
  const location = { pathname: window.location.pathname, search: window.location.search, href: window.location.href };
  vi.stubGlobal("location", location);
  return location;
}

describe("accept invite page", () => {
  beforeEach(() => {
    resetLoginRedirectForTests();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    resetLoginRedirectForTests();
    window.history.pushState({}, "", "/");
  });

  test("signed out: explains the invite and links to GitHub sign-in with next=/invite/{token}", async () => {
    const location = stubLocationAt(INVITE_PAGE);
    const before = location.href;
    server.use(http.get(ME_PATH, () => problem(401, "UNAUTHENTICATED", "Your session ended.")));
    const router = renderRoute(INVITE_PAGE);

    expect(await screen.findByRole("heading", { level: 1, name: "You're invited to join an organization" })).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Sign in with GitHub" })).toHaveAttribute("href", SIGN_IN);
    expect(screen.queryByRole("button", ACCEPT_BUTTON)).not.toBeInTheDocument();
    expect(router.state.location.pathname).toBe(INVITE_PAGE);
    expect(location.href).toBe(before);
  });

  test("signed out: the /me 401 does not redirect to /login", async () => {
    const location = stubLocationAt(INVITE_PAGE);
    const before = location.href;
    server.use(http.get(ME_PATH, () => problem(401, "UNAUTHENTICATED", "Your session ended.")));
    renderRoute(INVITE_PAGE);

    expect(await screen.findByRole("link", { name: "Sign in with GitHub" })).toBeInTheDocument();
    expect(location.href).toBe(before);
  });

  test("signed out: returning to the tab does not refetch /me, so the card does not flash to a skeleton", async () => {
    const location = stubLocationAt(INVITE_PAGE);
    const before = location.href;
    const reads = { count: 0 };
    server.use(
      http.get(ME_PATH, () => {
        reads.count += 1;
        return problem(401, "UNAUTHENTICATED", "Your session ended.");
      }),
    );
    renderRoute(INVITE_PAGE);
    expect(await screen.findByRole("link", { name: "Sign in with GitHub" })).toBeInTheDocument();

    // TanStack refetches stale queries when the document becomes visible again.
    Object.defineProperty(document, "visibilityState", { configurable: true, get: () => "visible" });
    window.dispatchEvent(new Event("visibilitychange"));
    await new Promise((resolve) => setTimeout(resolve, 50));
    delete (document as { visibilityState?: string }).visibilityState;

    expect(reads.count).toBe(1);
    expect(screen.getByRole("link", { name: "Sign in with GitHub" })).toBeInTheDocument();
    expect(location.href).toBe(before);
  });

  test("signed in: Accept posts once and redirects to the org on success", async () => {
    const user = userEvent.setup();
    signedInVisitor();
    landOnOrg();
    const calls = serveAccept(() => joinedOrg1());
    const router = renderRoute(INVITE_PAGE);

    await user.click(await screen.findByRole("button", ACCEPT_BUTTON));

    await waitFor(() => expect(router.state.location.pathname).toBe("/orgs/org1"), { timeout: 4000 });
    expect(calls.count).toBe(1);
  });

  test("ready state says which GitHub account joins", async () => {
    signedInVisitor();
    serveAccept(() => joinedOrg1());
    renderRoute(INVITE_PAGE);

    expect(
      await screen.findByText("Accepting adds @octocat to the organization, with the role the invite gives you."),
    ).toBeInTheDocument();
  });

  test("after accept, Back does not reopen the spent invite link", async () => {
    const user = userEvent.setup();
    signedInVisitor();
    landOnOrg();
    serveAccept(() => joinedOrg1());
    const router = renderRoute(INVITE_PAGE);

    await user.click(await screen.findByRole("button", ACCEPT_BUTTON));
    await waitFor(() => expect(router.state.location.pathname).toBe("/orgs/org1"), { timeout: 4000 });

    // The invite page was replaced by the org, so going back stays on the org and never reaches /invite/.
    act(() => {
      router.history.back();
    });
    await waitFor(() => expect(router.state.location.pathname).toBe("/orgs/org1"));
  });

  test("accept button is aria-disabled while the request is in flight, and a double click posts once", async () => {
    const user = userEvent.setup();
    signedInVisitor();
    landOnOrg();
    let release: () => void = () => {};
    const gate = new Promise<void>((resolve) => {
      release = resolve;
    });
    const calls = serveAccept(async () => {
      await gate;
      return joinedOrg1();
    });
    const router = renderRoute(INVITE_PAGE);

    await user.dblClick(await screen.findByRole("button", ACCEPT_BUTTON));

    await waitFor(() => expect(screen.getByRole("button", ACCEPT_BUTTON)).toHaveAttribute("aria-disabled", "true"));
    expect(calls.count).toBe(1);
    release();
    await waitFor(() => expect(router.state.location.pathname).toBe("/orgs/org1"), { timeout: 4000 });
    expect(calls.count).toBe(1);
  });

  test("success waits for the /me refetch before navigating to the org", async () => {
    const user = userEvent.setup();
    const log: string[] = [];
    const store = { member: false };
    // Reads made after the accept. Page-load reads are not counted: their number varies with timing.
    const afterJoin = { count: 0 };
    let releaseMe: () => void = () => {};
    const meHeld = new Promise<void>((resolve) => {
      releaseMe = resolve;
    });
    landOnOrg();
    server.use(
      http.get(ME_PATH, async () => {
        log.push("me");
        if (store.member) {
          afterJoin.count += 1;
          // The read after the accept is held until the test releases it.
          await meHeld;
        }
        return HttpResponse.json({ ...defaultMe, orgs: store.member ? [ORG1_MEMBERSHIP] : [] });
      }),
    );
    serveAccept(() => {
      log.push("accept");
      store.member = true;
      return joinedOrg1();
    });
    const router = renderRoute(INVITE_PAGE);
    router.subscribe("onResolved", ({ toLocation }) => {
      if (toLocation.pathname === "/orgs/org1") log.push("navigate");
    });

    await user.click(await screen.findByRole("button", ACCEPT_BUTTON));

    await waitFor(() => expect(afterJoin.count).toBe(1));
    expect(router.state.location.pathname).toBe(INVITE_PAGE);
    expect(screen.getByRole("button", ACCEPT_BUTTON)).toHaveAttribute("aria-disabled", "true");
    expect(log).not.toContain("navigate");

    releaseMe();
    await waitFor(() => expect(router.state.location.pathname).toBe("/orgs/org1"), { timeout: 4000 });
    const afterAccept = log.slice(log.indexOf("accept"));
    expect(afterAccept.indexOf("me")).toBeLessThan(afterAccept.indexOf("navigate"));
  });

  test("a failing /me refetch after a successful accept still navigates to the org", async () => {
    const user = userEvent.setup();
    signedInVisitor({ failAfterJoin: true });
    landOnOrg();
    const calls = serveAccept(() => joinedOrg1());
    const router = renderRoute(INVITE_PAGE);

    await user.click(await screen.findByRole("button", ACCEPT_BUTTON));

    await waitFor(() => expect(router.state.location.pathname).toBe("/orgs/org1"), { timeout: 4000 });
    expect(calls.count).toBe(1);
  });

  test("410 shows the expired or used state with a link to EmitKit home, and moves focus to its heading", async () => {
    const user = userEvent.setup();
    signedInVisitor();
    serveAccept(() => problem(410, "GONE", "this invite has expired"));
    renderRoute(INVITE_PAGE);

    await user.click(await screen.findByRole("button", ACCEPT_BUTTON));

    expect(await screen.findByRole("alert")).toHaveTextContent("This invite has expired or was already used.");
    // A signed-in visitor gets a 410 too, so a sign-in link would show them a form they do not need.
    expect(screen.getByRole("link", { name: "Go to EmitKit" })).toHaveAttribute("href", "/");
    expect(screen.queryByRole("button", ACCEPT_BUTTON)).not.toBeInTheDocument();
    expect(screen.getByRole("heading", { level: 1, name: "Invite unavailable" })).toHaveFocus();
  });

  test("409 shows already-a-member as a neutral status with a link to the org", async () => {
    const user = userEvent.setup();
    signedInVisitor();
    serveAccept(() => problem(409, "CONFLICT", "you are already a member of this organization", { orgId: "org1" }));
    renderRoute(INVITE_PAGE);

    await user.click(await screen.findByRole("button", ACCEPT_BUTTON));

    expect(await screen.findByText("You are already a member of this organization.")).toHaveAttribute("role", "status");
    expect(screen.getByRole("link", { name: "Go to the organization" })).toHaveAttribute("href", "/orgs/org1");
    expect(screen.queryByRole("button", ACCEPT_BUTTON)).not.toBeInTheDocument();
  });

  test("409 without an org id links to the home page", async () => {
    const user = userEvent.setup();
    signedInVisitor();
    serveAccept(() => problem(409, "CONFLICT", "you are already a member of this organization"));
    renderRoute(INVITE_PAGE);

    await user.click(await screen.findByRole("button", ACCEPT_BUTTON));

    expect(await screen.findByRole("link", { name: "Go to EmitKit" })).toHaveAttribute("href", "/");
  });

  test("404 shows the invalid link state", async () => {
    const user = userEvent.setup();
    signedInVisitor();
    serveAccept(() => problem(404, "NOT_FOUND", "invite not found"));
    renderRoute(INVITE_PAGE);

    await user.click(await screen.findByRole("button", ACCEPT_BUTTON));

    expect(await screen.findByRole("alert")).toHaveTextContent("This invite link is not valid.");
    expect(screen.queryByRole("button", ACCEPT_BUTTON)).not.toBeInTheDocument();
  });

  test("a 401 from accept (session ended on the page) shows the signed-out state, not a dead end", async () => {
    const user = userEvent.setup();
    const location = stubLocationAt(INVITE_PAGE);
    const before = location.href;
    signedInVisitor();
    serveAccept(() => problem(401, "UNAUTHENTICATED", "Your session ended."));
    const router = renderRoute(INVITE_PAGE);

    await user.click(await screen.findByRole("button", ACCEPT_BUTTON));

    expect(await screen.findByRole("link", { name: "Sign in with GitHub" })).toHaveAttribute("href", SIGN_IN);
    expect(router.state.location.pathname).toBe(INVITE_PAGE);
    expect(location.href).toBe(before);
  });

  test("another accept failure shows its message and Accept still retries", async () => {
    const user = userEvent.setup();
    const visitor = signedInVisitor();
    landOnOrg();
    let failing = true;
    const calls = serveAccept(() => {
      if (failing) return problem(500, "INTERNAL", "Could not accept the invite. Try again.");
      visitor.member = true;
      return joinedOrg1();
    });
    const router = renderRoute(INVITE_PAGE);

    await user.click(await screen.findByRole("button", ACCEPT_BUTTON));
    expect(await screen.findByRole("alert")).toHaveTextContent("Could not accept the invite. Try again.");

    failing = false;
    await user.click(screen.getByRole("button", ACCEPT_BUTTON));

    await waitFor(() => expect(router.state.location.pathname).toBe("/orgs/org1"), { timeout: 4000 });
    expect(calls.count).toBe(2);
  });

  test("a failing session check shows an error with retry", async () => {
    const user = userEvent.setup();
    let failing = true;
    server.use(
      http.get(ME_PATH, () =>
        failing ? problem(500, "INTERNAL", "Could not check your session.") : HttpResponse.json(defaultMe),
      ),
    );
    renderRoute(INVITE_PAGE);

    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent("Could not check your session.");
    failing = false;
    await user.click(within(alert).getByRole("button", { name: "Retry" }));

    expect(await screen.findByRole("button", ACCEPT_BUTTON)).toBeInTheDocument();
  });

  test("shows a loading status while the session is checked", async () => {
    let release: () => void = () => {};
    const gate = new Promise<void>((resolve) => {
      release = resolve;
    });
    server.use(
      http.get(ME_PATH, async () => {
        await gate;
        return HttpResponse.json(defaultMe);
      }),
    );
    renderRoute(INVITE_PAGE);

    expect(await screen.findByRole("status")).toHaveTextContent("Loading invite…");
    release();
    expect(await screen.findByRole("button", ACCEPT_BUTTON)).toBeInTheDocument();
  });
});
