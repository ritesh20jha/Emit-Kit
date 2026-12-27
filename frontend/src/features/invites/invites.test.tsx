import { screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { afterEach, beforeEach, describe, expect, test, vi } from "vitest";
import type { components } from "@/lib/api/generated/schema";
import type { FeatureFlag } from "@/lib/features";
import { defaultMe } from "@/test/msw/handlers/me";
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
function problem(status: number, code: string, detail: string) {
  return HttpResponse.json({ type: "about:blank", title: "Error", status, code, detail }, { status });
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
    const store = serveInvites([pending]);
    server.use(http.delete(CANCEL_PATH, () => problem(500, "INTERNAL", "The invite could not be cancelled.")));
    renderRoute(PAGE);

    await user.click(await screen.findByRole("button", { name: "Cancel invite to ada@example.test" }));
    const confirm = await screen.findByRole("dialog", { name: "Cancel invite to ada@example.test?" });
    await user.click(within(confirm).getByRole("button", { name: "Cancel invite" }));

    expect(await within(confirm).findByText("The invite could not be cancelled.")).toBeInTheDocument();
    expect(screen.getByRole("dialog", { name: "Cancel invite to ada@example.test?" })).toBeInTheDocument();
    expect(store.rows).toHaveLength(1);
    expect(screen.queryByText("Invite cancelled")).not.toBeInTheDocument();
  });

  test("a non-409 create failure shows the alert and keeps the input", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serveInvites([pending]);
    server.use(http.post(LIST_PATH, () => problem(500, "INTERNAL", "The invite could not be sent.")));
    renderRoute(PAGE);

    const dialog = await openInviteDialog(user);
    await user.type(within(dialog).getByLabelText("Email"), "new@example.test");
    await user.click(within(dialog).getByRole("button", { name: "Send invite" }));

    expect(await within(dialog).findByRole("alert")).toHaveTextContent("The invite could not be sent.");
    expect(within(dialog).getByLabelText("Email")).toHaveValue("new@example.test");
    expect(store.sent).toEqual([]);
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
