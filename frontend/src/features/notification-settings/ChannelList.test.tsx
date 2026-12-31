import { screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import type { FeatureFlag } from "@/lib/features";
import type { components } from "@/lib/api/generated/schema";
import { defaultMe } from "@/test/msw/handlers/me";
import { server } from "@/test/msw/server";
import { renderRoute } from "@/test/renderRoute";
import { toast } from "@/ui";

type ChannelResponse = components["schemas"]["ChannelResponse"];
type MeResponse = components["schemas"]["MeResponse"];
type MemberResponse = components["schemas"]["MemberResponse"];
type Role = components["schemas"]["Role"];

const ME_PATH = "/api/v1/me";
const CHANNELS_PATH = "/api/v1/orgs/:orgId/notification-channels";
const CHANNEL_PATH = "/api/v1/orgs/:orgId/notification-channels/:cid";
const TEST_PATH = "/api/v1/orgs/:orgId/notification-channels/:cid/test";
const MEMBERS_PATH = "/api/v1/orgs/:orgId/members";
const RULES_PATH = "/api/v1/orgs/:orgId/notification-rules";
const PROJECTS_PATH = "/api/v1/orgs/:orgId/projects";
const ROUTE = "/orgs/org1/settings/notifications";
const NOT_FOUND = "Page not found";
const SETTINGS_DESCRIPTION = "Organization details and how they are kept in step with GitHub.";
const NO_ACCESS = "You need admin access to manage notification channels. Ask an org admin.";
const SERVER_FAILURE = { type: "about:blank", title: "Storage", status: 500, code: "STORAGE_ERROR" };
const DELETE_FAILED = { ...SERVER_FAILURE, detail: "The channel could not be deleted." };

const channels: ChannelResponse[] = [
  {
    id: "c1",
    kind: "EMAIL",
    name: "Release team",
    enabled: true,
    target: "team@example.test, ops@example.test",
    lastError: null,
    lastErrorAt: null,
    createdAt: "2026-11-01T10:00:00Z",
  },
  {
    id: "c2",
    kind: "SLACK",
    name: "eng-alerts",
    enabled: true,
    target: "hooks.slack.com/…",
    lastError: "slack returned 404",
    lastErrorAt: "2026-12-20T09:15:00Z",
    createdAt: "2026-11-02T10:00:00Z",
  },
  {
    id: "c3",
    kind: "DISCORD",
    name: "Docs bot",
    enabled: false,
    target: "discord.com/api/webhooks/…",
    lastError: null,
    lastErrorAt: null,
    createdAt: "2026-11-05T10:00:00Z",
  },
];

/** Two admins and an editor, so the NoAccessState line lists the admin logins. */
const members: MemberResponse[] = [
  { userId: "u1", login: "octocat", name: "Octo Cat", avatarUrl: "https://example.test/octo.png", role: "ADMIN", roleSource: "SYNC" },
  { userId: "u2", login: "monalisa", name: null, avatarUrl: "https://example.test/mona.png", role: "ADMIN", roleSource: "SYNC" },
  { userId: "u3", login: "hubot", name: "Hubot", avatarUrl: "https://example.test/hubot.png", role: "EDITOR", roleSource: "MANUAL" },
];

/** Every request the page sends, as "METHOD /path", so a test can check what went over the wire. */
let requests: string[] = [];

// Radix calls these when a dialog opens; jsdom lacks them.
Element.prototype.hasPointerCapture = () => false;
Element.prototype.releasePointerCapture = () => {};
Element.prototype.scrollIntoView = () => {};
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

function me(role: Role = "ADMIN", features: FeatureFlag[] = ["NOTIFICATIONS"]): MeResponse {
  return { ...defaultMe, orgs: [{ orgId: "org1", name: "Acme", slug: "acme", isPersonal: false, role }], features };
}

/** Signs the user in for every /me request, the org-scoped flag request included. */
function signedIn(role: Role = "ADMIN", features: FeatureFlag[] = ["NOTIFICATIONS"]) {
  server.use(http.get(ME_PATH, () => HttpResponse.json(me(role, features))));
}

/** Serves a mutable copy of the channels, so a delete is seen by the next read. */
function serveChannels(rows: ChannelResponse[] = channels) {
  const store = { rows: [...rows], deletes: [] as string[] };
  server.use(
    http.get(CHANNELS_PATH, () => HttpResponse.json(store.rows)),
    http.delete(CHANNEL_PATH, ({ params }) => {
      store.deletes.push(String(params.cid));
      store.rows = store.rows.filter((row) => row.id !== params.cid);
      return new HttpResponse(null, { status: 204 });
    }),
  );
  return store;
}

function requestsTo(suffix: string): string[] {
  return requests.filter((line) => line.replace(/^\S+ /, "").endsWith(suffix));
}

/** The table row that holds `text`. */
function rowWith(table: HTMLElement, text: string): HTMLElement {
  const row = within(table).getByText(text).closest("tr");
  if (row === null) throw new Error(`no table row holds ${text}`);
  return row;
}

beforeEach(() => {
  stubViewport(1280);
  requests = [];
  server.use(
    http.get(CHANNELS_PATH, () => HttpResponse.json(channels)),
    http.get(MEMBERS_PATH, () => HttpResponse.json(members)),
    http.get(RULES_PATH, () => HttpResponse.json([])),
    http.get(PROJECTS_PATH, () => HttpResponse.json({ items: [], nextCursor: null })),
  );
  server.events.on("request:start", ({ request }) => {
    requests.push(`${request.method} ${new URL(request.url).pathname}`);
  });
});

afterEach(() => {
  server.events.removeAllListeners();
  // Toasts live in a module-level store, so one test's toast would show in the next test without this.
  toast.dismiss();
});

describe("notification channel list", () => {
  it("loading_showsSkeletonRows", async () => {
    signedIn();
    server.use(http.get(CHANNELS_PATH, () => new Promise<never>(() => {})));
    renderRoute(ROUTE);

    // The Channels heading means the list is mounted, so its own skeleton is the one looked for.
    expect(await screen.findByRole("heading", { name: "Channels", level: 2 }, { timeout: 5000 })).toBeInTheDocument();
    await waitFor(() => expect(requestsTo("/notification-channels")).toHaveLength(1));
    const busy = screen.getByText("Loading notification channels…").closest("[aria-busy]");
    expect(busy).toHaveAttribute("aria-busy", "true");
    expect(screen.queryByText("No notification channels yet")).not.toBeInTheDocument();
    expect(screen.queryByRole("table", { name: "Notification channels" })).not.toBeInTheDocument();
    // The rules panel shows only once the channels have loaded, and reads no rules before then.
    expect(screen.queryByRole("region", { name: "Rules" })).not.toBeInTheDocument();
    expect(requestsTo("/notification-rules")).toHaveLength(0);
  });

  it("flagPending_showsTheSkeletonAndSendsNoChannelRequest", async () => {
    signedIn();
    server.use(
      http.get(ME_PATH, ({ request }) => {
        // Only the org-scoped flag read waits; the global /me still answers.
        if (new URL(request.url).searchParams.has("orgId")) return new Promise<never>(() => {});
        return HttpResponse.json(me());
      }),
    );
    renderRoute(ROUTE);

    const busy = (await screen.findByText("Loading notification channels…")).closest("[aria-busy]");
    expect(busy).toHaveAttribute("aria-busy", "true");
    expect(screen.queryByRole("heading", { name: "Channels", level: 2 })).not.toBeInTheDocument();
    expect(requestsTo("/notification-channels")).toHaveLength(0);
  });

  it("empty_showsEmptyStateWithAddChannelAction", async () => {
    signedIn();
    server.use(http.get(CHANNELS_PATH, () => HttpResponse.json([])));
    renderRoute(ROUTE);

    expect(await screen.findByText("No notification channels yet")).toBeInTheDocument();
    const channelsPanel = screen.getByRole("region", { name: "Channels" });
    expect(within(channelsPanel).getByRole("button", { name: "Add channel" })).toBeInTheDocument();
    expect(screen.queryByRole("table", { name: "Notification channels" })).not.toBeInTheDocument();
  });

  it("error_showsErrorStateWithRetry", async () => {
    const user = userEvent.setup();
    signedIn();
    let calls = 0;
    server.use(
      http.get(CHANNELS_PATH, () => {
        calls += 1;
        return HttpResponse.json(SERVER_FAILURE, { status: 500 });
      }),
    );
    renderRoute(ROUTE);

    expect(await screen.findByRole("alert")).toHaveTextContent("STORAGE_ERROR");
    server.use(http.get(CHANNELS_PATH, () => HttpResponse.json(channels)));
    await user.click(screen.getByRole("button", { name: "Retry" }));

    expect(await screen.findByRole("table", { name: "Notification channels" })).toBeInTheDocument();
    expect(calls).toBe(1);
  });

  it("forbidden_showsNoAccessState", async () => {
    // The client believes the user is an admin, so the server's 403 is what shows the state.
    signedIn();
    server.use(
      http.get(CHANNELS_PATH, () =>
        HttpResponse.json({ type: "about:blank", title: "Forbidden", status: 403, code: "FORBIDDEN" }, { status: 403 }),
      ),
    );
    renderRoute(ROUTE);

    expect(await screen.findByText(NO_ACCESS)).toBeInTheDocument();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
    expect(screen.queryByRole("table", { name: "Notification channels" })).not.toBeInTheDocument();
    expect(screen.queryByRole("region", { name: "Rules" })).not.toBeInTheDocument();
    expect(requestsTo("/notification-rules")).toHaveLength(0);
  });

  it("nonAdmin_showsNoAccessStateWithAdminLogins_andSendsNoChannelRequest", async () => {
    signedIn("EDITOR");
    renderRoute(ROUTE);

    expect(await screen.findByText(NO_ACCESS)).toBeInTheDocument();
    expect(await screen.findByText("Org admins: octocat, monalisa")).toBeInTheDocument();
    expect(requestsTo("/notification-channels")).toHaveLength(0);
    expect(requestsTo("/notification-rules")).toHaveLength(0);
  });

  it("nonAdmin_showsNoAccessAtOnce_andTheAdminsLineFillsInWhenMembersArrive", async () => {
    let releaseMembers!: () => void;
    const membersGate = new Promise<void>((resolve) => {
      releaseMembers = resolve;
    });
    signedIn("EDITOR");
    server.use(
      http.get(MEMBERS_PATH, async () => {
        await membersGate;
        return HttpResponse.json(members);
      }),
    );
    renderRoute(ROUTE);

    expect(await screen.findByText(NO_ACCESS)).toBeInTheDocument();
    expect(screen.queryByText("Loading notification channels…")).not.toBeInTheDocument();
    expect(screen.queryByText(/Org admins/)).not.toBeInTheDocument();

    releaseMembers();
    expect(await screen.findByText("Org admins: octocat, monalisa")).toBeInTheDocument();
  });

  it("nonAdmin_showsExactlyOneNoAccessState_andNoChannelsOrRulesPanel", async () => {
    signedIn("EDITOR");
    renderRoute(ROUTE);

    expect(await screen.findByText(NO_ACCESS)).toBeInTheDocument();
    expect(screen.getAllByText(NO_ACCESS)).toHaveLength(1);
    expect(screen.queryByRole("heading", { name: "Channels", level: 2 })).not.toBeInTheDocument();
    expect(screen.queryByRole("heading", { name: "Rules", level: 2 })).not.toBeInTheDocument();
    expect(requestsTo("/notification-rules")).toHaveLength(0);
  });

  it("channels_showKindNameEnabledAndLastError", async () => {
    signedIn();
    renderRoute(ROUTE);

    const table = await screen.findByRole("table", { name: "Notification channels" });
    expect(within(table).getAllByRole("row")).toHaveLength(channels.length + 1);

    const slack = rowWith(table, "eng-alerts");
    expect(within(slack).getByText("Slack")).toBeInTheDocument();
    expect(within(slack).getByText("hooks.slack.com/…")).toBeInTheDocument();
    expect(within(slack).getByText("Enabled")).toBeInTheDocument();
    expect(within(slack).getByText("slack returned 404")).toBeInTheDocument();

    const discord = rowWith(table, "Docs bot");
    expect(within(discord).getByText("Discord")).toBeInTheDocument();
    expect(within(discord).getByText("Disabled")).toBeInTheDocument();
  });

  it("longNameAndError_areShownWhole", async () => {
    const longName = "n".repeat(255);
    const longError = "e".repeat(1000);
    signedIn();
    server.use(
      http.get(CHANNELS_PATH, () =>
        HttpResponse.json([{ ...channels[1], name: longName, lastError: longError }]),
      ),
    );
    renderRoute(ROUTE);

    const table = await screen.findByRole("table", { name: "Notification channels" });
    expect(within(table).getByText(longName)).toBeInTheDocument();
    expect(within(table).getByText(longError)).toBeInTheDocument();
  });

  it("sendTest_posts202_showsTestSentToast", async () => {
    const user = userEvent.setup();
    signedIn();
    server.use(
      http.post(TEST_PATH, () => HttpResponse.json({ status: "queued" }, { status: 202 })),
    );
    renderRoute(ROUTE);

    await user.click(await screen.findByRole("button", { name: "Send test to eng-alerts" }));

    expect(await screen.findByText("Test sent")).toBeInTheDocument();
    expect(requests).toContain("POST /api/v1/orgs/org1/notification-channels/c2/test");
  });

  it("sendTest_busyStateStaysOnItsRow", async () => {
    const user = userEvent.setup();
    signedIn();
    let release!: () => void;
    const gate = new Promise<void>((resolve) => {
      release = resolve;
    });
    server.use(
      http.post(TEST_PATH, async () => {
        await gate;
        return HttpResponse.json({ status: "queued" }, { status: 202 });
      }),
    );
    renderRoute(ROUTE);
    const table = await screen.findByRole("table", { name: "Notification channels" });

    await user.click(within(rowWith(table, "eng-alerts")).getByRole("button", { name: "Send test to eng-alerts" }));

    const busy = within(rowWith(table, "eng-alerts")).getByRole("button", { name: "Send test to eng-alerts" });
    expect(busy).toHaveAttribute("aria-busy", "true");
    const other = within(rowWith(table, "Release team")).getByRole("button", { name: "Send test to Release team" });
    expect(other).not.toHaveAttribute("aria-busy");
    expect(other).not.toHaveAttribute("aria-disabled");

    release();
    expect(await screen.findByText("Test sent")).toBeInTheDocument();
  });

  it("delete_confirms_thenDeletesAndRefetches", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serveChannels();
    renderRoute(ROUTE);
    const table = await screen.findByRole("table", { name: "Notification channels" });

    await user.click(within(table).getByRole("button", { name: "Delete eng-alerts" }));
    const dialog = await screen.findByRole("dialog");
    await user.click(within(dialog).getByRole("button", { name: "Delete channel" }));

    await waitFor(() => expect(within(table).queryByText("eng-alerts")).not.toBeInTheDocument());
    expect(store.deletes).toEqual(["c2"]);
    expect(within(table).getByText("Release team")).toBeInTheDocument();
  });

  it("afterDelete_focusGoesToTheChannelsHeading", async () => {
    const user = userEvent.setup();
    signedIn();
    serveChannels();
    renderRoute(ROUTE);
    const table = await screen.findByRole("table", { name: "Notification channels" });

    await user.click(within(table).getByRole("button", { name: "Delete eng-alerts" }));
    await user.click(within(await screen.findByRole("dialog")).getByRole("button", { name: "Delete channel" }));

    await waitFor(() => expect(screen.getByRole("heading", { name: "Channels", level: 2 })).toHaveFocus());
  });

  it("deleteFails_keepsTheRowAndToastsTheError", async () => {
    const user = userEvent.setup();
    signedIn();
    server.use(
      http.get(CHANNELS_PATH, () => HttpResponse.json(channels)),
      http.delete(CHANNEL_PATH, () => HttpResponse.json(DELETE_FAILED, { status: 500 })),
    );
    renderRoute(ROUTE);
    const table = await screen.findByRole("table", { name: "Notification channels" });

    await user.click(within(table).getByRole("button", { name: "Delete eng-alerts" }));
    await user.click(within(await screen.findByRole("dialog")).getByRole("button", { name: "Delete channel" }));

    expect(await screen.findByText(DELETE_FAILED.detail)).toBeInTheDocument();
    expect(within(table).getByText("eng-alerts")).toBeInTheDocument();
    expect(requests).toContain("DELETE /api/v1/orgs/org1/notification-channels/c2");
  });

  it("flagOff_pageShowsNotFound_noRequest", async () => {
    signedIn("ADMIN", []);
    renderRoute(ROUTE);

    expect(await screen.findByText(NOT_FOUND)).toBeInTheDocument();
    // The settings layout renders around the not-found state; the root not-found page has neither of these.
    expect(screen.getByRole("heading", { name: "Settings", level: 1 })).toBeInTheDocument();
    expect(screen.getByText(SETTINGS_DESCRIPTION)).toBeInTheDocument();
    expect(requestsTo("/notification-channels")).toHaveLength(0);
  });

  it("aRefetchThat403s_showsNoAccessStateOverTheCachedRows", async () => {
    const user = userEvent.setup();
    signedIn();
    let forbidden = false;
    server.use(
      http.get(CHANNELS_PATH, () =>
        forbidden
          ? HttpResponse.json({ type: "about:blank", title: "Forbidden", status: 403, code: "FORBIDDEN" }, { status: 403 })
          : HttpResponse.json(channels),
      ),
      http.post(TEST_PATH, () => HttpResponse.json({ status: "queued" }, { status: 202 })),
    );
    renderRoute(ROUTE);
    const table = await screen.findByRole("table", { name: "Notification channels" });

    // A successful test send re-reads the list, and that read now answers 403.
    forbidden = true;
    await user.click(within(table).getByRole("button", { name: "Send test to eng-alerts" }));

    expect(await screen.findByText(NO_ACCESS)).toBeInTheDocument();
    expect(screen.queryByRole("table", { name: "Notification channels" })).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Add channel" })).not.toBeInTheDocument();
  });

  it("delete_refetchesTheRules", async () => {
    const user = userEvent.setup();
    signedIn();
    serveChannels();
    renderRoute(ROUTE);
    const table = await screen.findByRole("table", { name: "Notification channels" });
    await waitFor(() => expect(requestsTo("/notification-rules")).toHaveLength(1));

    await user.click(within(table).getByRole("button", { name: "Delete eng-alerts" }));
    await user.click(within(await screen.findByRole("dialog")).getByRole("button", { name: "Delete channel" }));

    await waitFor(() => expect(requestsTo("/notification-rules")).toHaveLength(2));
  });

  it("delete_dialogStaysOpenUntilTheListIsReadAgain", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serveChannels();
    let reads = 0;
    let release!: () => void;
    const gate = new Promise<void>((resolve) => {
      release = resolve;
    });
    server.use(
      http.get(CHANNELS_PATH, async () => {
        reads += 1;
        // Holds the read that follows the delete, so the row is still on screen while the dialog is open.
        if (reads > 1) await gate;
        return HttpResponse.json(store.rows);
      }),
    );
    renderRoute(ROUTE);
    const table = await screen.findByRole("table", { name: "Notification channels" });

    await user.click(within(table).getByRole("button", { name: "Delete eng-alerts" }));
    await user.click(within(await screen.findByRole("dialog")).getByRole("button", { name: "Delete channel" }));

    await waitFor(() => expect(reads).toBe(2));
    expect(store.deletes).toEqual(["c2"]);
    expect(screen.getByRole("dialog")).toBeInTheDocument();

    release();
    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
    expect(within(table).queryByText("eng-alerts")).not.toBeInTheDocument();
  });

  it("deleteCancelled_sendsNoDelete_andFocusReturnsToTheRowsDeleteButton", async () => {
    const user = userEvent.setup();
    signedIn();
    serveChannels();
    renderRoute(ROUTE);
    const table = await screen.findByRole("table", { name: "Notification channels" });

    await user.click(within(table).getByRole("button", { name: "Delete eng-alerts" }));
    const dialog = await screen.findByRole("dialog");
    expect(requests.some((line) => line.startsWith("DELETE"))).toBe(false);

    await user.click(within(dialog).getByRole("button", { name: "Cancel" }));

    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
    expect(within(table).getByRole("button", { name: "Delete eng-alerts" })).toHaveFocus();
    expect(requests.some((line) => line.startsWith("DELETE"))).toBe(false);
  });

  it("deleteOfAChannelDeletedElsewhere_rowLeaves_andFocusGoesToTheChannelsHeading", async () => {
    const user = userEvent.setup();
    signedIn();
    const rows = [...channels];
    server.use(
      http.get(CHANNELS_PATH, () => HttpResponse.json(rows)),
      http.delete(CHANNEL_PATH, ({ params }) => {
        // The channel is gone on the server already, so the delete answers 404 and the list no longer has it.
        const index = rows.findIndex((row) => row.id === params.cid);
        if (index >= 0) rows.splice(index, 1);
        return HttpResponse.json({ type: "about:blank", title: "Not found", status: 404, code: "NOT_FOUND", detail: "The channel is gone." }, { status: 404 });
      }),
    );
    renderRoute(ROUTE);
    const table = await screen.findByRole("table", { name: "Notification channels" });

    await user.click(within(table).getByRole("button", { name: "Delete eng-alerts" }));
    await user.click(within(await screen.findByRole("dialog")).getByRole("button", { name: "Delete channel" }));

    expect(await screen.findByText("The channel is gone.")).toBeInTheDocument();
    await waitFor(() => expect(within(table).queryByText("eng-alerts")).not.toBeInTheDocument());
    await waitFor(() => expect(screen.getByRole("heading", { name: "Channels", level: 2 })).toHaveFocus());
  });

  it("sendTestToAChannelDeletedElsewhere_rowLeaves", async () => {
    const user = userEvent.setup();
    signedIn();
    const rows = [...channels];
    server.use(
      http.get(CHANNELS_PATH, () => HttpResponse.json(rows)),
      http.post(TEST_PATH, ({ params }) => {
        const index = rows.findIndex((row) => row.id === params.cid);
        if (index >= 0) rows.splice(index, 1);
        return HttpResponse.json({ type: "about:blank", title: "Not found", status: 404, code: "NOT_FOUND", detail: "The channel is gone." }, { status: 404 });
      }),
    );
    renderRoute(ROUTE);
    const table = await screen.findByRole("table", { name: "Notification channels" });

    await user.click(within(table).getByRole("button", { name: "Send test to eng-alerts" }));

    expect(await screen.findByText("The channel is gone.")).toBeInTheDocument();
    await waitFor(() => expect(within(table).queryByText("eng-alerts")).not.toBeInTheDocument());
  });

  it("deleteFails_focusReturnsToTheRowsDeleteButton_becauseTheRowIsStillThere", async () => {
    const user = userEvent.setup();
    signedIn();
    server.use(
      http.get(CHANNELS_PATH, () => HttpResponse.json(channels)),
      http.delete(CHANNEL_PATH, () => HttpResponse.json(DELETE_FAILED, { status: 500 })),
    );
    renderRoute(ROUTE);
    const table = await screen.findByRole("table", { name: "Notification channels" });

    await user.click(within(table).getByRole("button", { name: "Delete eng-alerts" }));
    await user.click(within(await screen.findByRole("dialog")).getByRole("button", { name: "Delete channel" }));

    expect(await screen.findByText(DELETE_FAILED.detail)).toBeInTheDocument();
    await waitFor(() => expect(within(table).getByRole("button", { name: "Delete eng-alerts" })).toHaveFocus());
    expect(screen.getByRole("heading", { name: "Channels", level: 2 })).not.toHaveFocus();
  });

  it("flagRequestFails_showsErrorStateAndRetryRefetchesTheFlag", async () => {
    const user = userEvent.setup();
    let flagCalls = 0;
    server.use(
      http.get(ME_PATH, ({ request }) => {
        if (!new URL(request.url).searchParams.has("orgId")) return HttpResponse.json(me());
        flagCalls += 1;
        return flagCalls === 1 ? HttpResponse.json(SERVER_FAILURE, { status: 500 }) : HttpResponse.json(me());
      }),
    );
    renderRoute(ROUTE);

    expect(await screen.findByRole("alert")).toHaveTextContent("STORAGE_ERROR");
    expect(screen.queryByText(NOT_FOUND)).not.toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Retry" }));

    expect(await screen.findByRole("table", { name: "Notification channels" })).toBeInTheDocument();
    expect(flagCalls).toBe(2);
  });
});
