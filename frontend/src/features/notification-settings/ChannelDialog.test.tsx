import { fireEvent, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { components } from "@/lib/api/generated/schema";
import type { FeatureFlag } from "@/lib/features";
import { defaultMe } from "@/test/msw/handlers/me";
import { server } from "@/test/msw/server";
import { renderRoute } from "@/test/renderRoute";
import { stubRadixSelectApis, stubWidth } from "@/test/spec-source-dom";
import { toast } from "@/ui";

type ChannelResponse = components["schemas"]["ChannelResponse"];
type MeResponse = components["schemas"]["MeResponse"];

const ME_PATH = "/api/v1/me";
const CHANNELS_PATH = "/api/v1/orgs/:orgId/notification-channels";
const CHANNEL_PATH = "/api/v1/orgs/:orgId/notification-channels/:cid";
const ROUTE = "/orgs/org1/settings/notifications";

const SLACK_URL = "https://hooks.slack.com/services/T0/B0/x";
const DISCORD_URL = "https://discord.com/api/webhooks/123/abc";
const SLACK_MESSAGE = "Enter a Slack webhook URL that starts with https://hooks.slack.com/services/.";
const DISCORD_MESSAGE = "Enter a Discord webhook URL that starts with https://discord.com/api/webhooks/.";
const EMAIL_MESSAGE = "Enter valid email addresses, separated by commas.";
const EMAIL_COUNT_MESSAGE = "Use at most 10 addresses.";
const NAME_MESSAGE = "Enter a name.";
const TARGET_REQUIRED = "Enter at least one email address.";
const WEBHOOK_REQUIRED = "Enter the webhook URL.";

const SERVER_FAILURE = { type: "about:blank", title: "Validation", status: 400, code: "VALIDATION_FAILED" };
const SLACK_REJECTED = { ...SERVER_FAILURE, detail: "Slack target must be an https URL on hooks.slack.com under /services/" };

const releaseTeam: ChannelResponse = {
  id: "c1",
  kind: "EMAIL",
  name: "Release team",
  enabled: true,
  target: "team@example.test, ops@example.test",
  lastError: null,
  lastErrorAt: null,
  createdAt: "2026-11-01T10:00:00Z",
};

const engAlerts: ChannelResponse = {
  id: "c2",
  kind: "SLACK",
  name: "eng-alerts",
  enabled: true,
  target: "hooks.slack.com/…",
  lastError: null,
  lastErrorAt: null,
  createdAt: "2026-11-02T10:00:00Z",
};

const channels: ChannelResponse[] = [releaseTeam, engAlerts];

// Radix calls these when a dialog or select opens; jsdom lacks them.
stubRadixSelectApis();
globalThis.ResizeObserver ??= class {
  observe() {}
  unobserve() {}
  disconnect() {}
} as unknown as typeof ResizeObserver;

function me(features: FeatureFlag[] = ["NOTIFICATIONS"]): MeResponse {
  return { ...defaultMe, orgs: [{ orgId: "org1", name: "Acme", slug: "acme", isPersonal: false, role: "ADMIN" }], features };
}

/** The server as the dialog sees it: a mutable list, and every body a create or patch sent. */
function serve(rows: ChannelResponse[] = channels, overrides: { post?: () => Response; patch?: () => Response } = {}) {
  const store = {
    rows: [...rows],
    posts: [] as Record<string, unknown>[],
    patches: [] as { cid: string; body: Record<string, unknown> }[],
  };
  server.use(
    http.get(CHANNELS_PATH, () => HttpResponse.json(store.rows)),
    http.post(CHANNELS_PATH, async ({ request }) => {
      const body = (await request.json()) as Record<string, unknown>;
      store.posts.push(body);
      if (overrides.post) return overrides.post();
      const created = toResponse(`new${store.posts.length}`, body);
      store.rows = [...store.rows, created];
      return HttpResponse.json(created, { status: 201 });
    }),
    http.patch(CHANNEL_PATH, async ({ request, params }) => {
      const body = (await request.json()) as Record<string, unknown>;
      store.patches.push({ cid: String(params.cid), body });
      if (overrides.patch) return overrides.patch();
      const current = store.rows.find((row) => row.id === params.cid);
      if (current === undefined) return HttpResponse.json({ ...SERVER_FAILURE, status: 404 }, { status: 404 });
      const updated = { ...current, ...(body.name ? { name: String(body.name) } : {}), ...(typeof body.enabled === "boolean" ? { enabled: body.enabled } : {}) };
      store.rows = store.rows.map((row) => (row.id === current.id ? updated : row));
      return HttpResponse.json(updated);
    }),
  );
  return store;
}

/** The row the server returns for a create, with a target masked the way the server masks it. */
function toResponse(id: string, body: Record<string, unknown>): ChannelResponse {
  const kind = body.kind as ChannelResponse["kind"];
  const target = String(body.target);
  return {
    id,
    kind,
    name: String(body.name),
    enabled: typeof body.enabled === "boolean" ? body.enabled : true,
    target: kind === "EMAIL" ? target : `${new URL(target).host}/…`,
    lastError: null,
    lastErrorAt: null,
    createdAt: "2026-12-28T10:00:00Z",
  };
}

function signedIn(features: FeatureFlag[] = ["NOTIFICATIONS"]) {
  server.use(http.get(ME_PATH, () => HttpResponse.json(me(features))));
}

// Each refused URL is typed and submitted in turn, so the loops of edge cases need more than the default.
const LONG_LOOP = 20000;

// The route renders after a few requests, which can be slow on a cold start, so the first lookup waits longer.
const COLD_START = { timeout: 5000 };

async function openAdd(user: ReturnType<typeof userEvent.setup>) {
  // The rules panel's empty state has its own Add channel button, so this one is the Channels panel's.
  const channelsPanel = await screen.findByRole("region", { name: "Channels" }, COLD_START);
  await user.click(await within(channelsPanel).findByRole("button", { name: "Add channel" }, COLD_START));
  return screen.findByRole("dialog", { name: "Add notification channel" });
}

async function openEdit(user: ReturnType<typeof userEvent.setup>, name: string) {
  await user.click(await screen.findByRole("button", { name: `Edit ${name}` }, COLD_START));
  return screen.findByRole("dialog", { name: "Edit notification channel" });
}

async function pickKind(user: ReturnType<typeof userEvent.setup>, dialog: HTMLElement, label: string) {
  await user.click(within(dialog).getByRole("combobox", { name: "Kind" }));
  await user.click(await screen.findByRole("option", { name: label }));
}

async function submit(user: ReturnType<typeof userEvent.setup>, dialog: HTMLElement, label: string) {
  await user.click(within(dialog).getByRole("button", { name: label }));
}

let consoleSpies: ReturnType<typeof vi.spyOn>[] = [];

beforeEach(() => {
  stubWidth(true);
  // The page also mounts the rules panel, which reads these once the channels have loaded.
  server.use(
    http.get("/api/v1/orgs/:orgId/notification-rules", () => HttpResponse.json([])),
    http.get("/api/v1/orgs/:orgId/projects", () => HttpResponse.json({ items: [], nextCursor: null })),
  );
  consoleSpies = [vi.spyOn(console, "error"), vi.spyOn(console, "warn")];
});

afterEach(() => {
  // A test must not leave React or library warnings behind.
  for (const spy of consoleSpies) {
    expect(spy).not.toHaveBeenCalled();
    spy.mockRestore();
  }
  toast.dismiss();
});

describe("add and edit a notification channel", () => {
  it("addSlack_postsKindNameTargetEnabled", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serve();
    renderRoute(ROUTE);
    const dialog = await openAdd(user);

    await pickKind(user, dialog, "Slack");
    await user.type(within(dialog).getByLabelText("Name"), "eng-alerts");
    await user.type(within(dialog).getByLabelText("Webhook URL"), SLACK_URL);
    await submit(user, dialog, "Add channel");

    expect(await screen.findByText("Channel saved")).toBeInTheDocument();
    expect(store.posts).toEqual([{ kind: "SLACK", name: "eng-alerts", target: SLACK_URL, enabled: true }]);
  });

  it("addDiscord_postsTheWebhookUrl", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serve();
    renderRoute(ROUTE);
    const dialog = await openAdd(user);

    await pickKind(user, dialog, "Discord");
    await user.type(within(dialog).getByLabelText("Name"), "docs-bot");
    await user.type(within(dialog).getByLabelText("Webhook URL"), DISCORD_URL);
    await submit(user, dialog, "Add channel");

    await waitFor(() => expect(store.posts).toHaveLength(1));
    expect(store.posts[0]).toEqual({ kind: "DISCORD", name: "docs-bot", target: DISCORD_URL, enabled: true });
  });

  it("addEmail_trimsCommaSeparatedList", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serve();
    renderRoute(ROUTE);
    const dialog = await openAdd(user);

    await user.type(within(dialog).getByLabelText("Name"), "Ops");
    await user.type(within(dialog).getByLabelText("Email addresses"), " a@x.com , b@y.org ");
    await submit(user, dialog, "Add channel");

    await waitFor(() => expect(store.posts).toHaveLength(1));
    expect(store.posts[0]).toEqual({ kind: "EMAIL", name: "Ops", target: "a@x.com,b@y.org", enabled: true });
  });

  it("invalidEmail_showsFieldError_noPost", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serve();
    renderRoute(ROUTE);
    const dialog = await openAdd(user);

    await user.type(within(dialog).getByLabelText("Name"), "Ops");
    await user.type(within(dialog).getByLabelText("Email addresses"), "a@x.com, not-an-address");
    await submit(user, dialog, "Add channel");

    expect(await within(dialog).findByText(EMAIL_MESSAGE)).toBeInTheDocument();
    expect(within(dialog).getByLabelText("Email addresses")).toHaveAttribute("aria-invalid", "true");
    expect(store.posts).toHaveLength(0);
  });

  it("elevenEmails_showsFieldError_noPost", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serve();
    renderRoute(ROUTE);
    const dialog = await openAdd(user);

    const eleven = Array.from({ length: 11 }, (_, index) => `user${index}@example.test`).join(",");
    await user.type(within(dialog).getByLabelText("Name"), "Ops");
    await user.click(within(dialog).getByLabelText("Email addresses"));
    await user.paste(eleven);
    await submit(user, dialog, "Add channel");

    expect(await within(dialog).findByText(EMAIL_COUNT_MESSAGE)).toBeInTheDocument();
    expect(store.posts).toHaveLength(0);
  });

  it("slackUrlWrongHost_showsFieldError_noPost", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serve();
    renderRoute(ROUTE);
    const dialog = await openAdd(user);

    await pickKind(user, dialog, "Slack");
    await user.type(within(dialog).getByLabelText("Name"), "eng-alerts");
    await user.type(within(dialog).getByLabelText("Webhook URL"), "https://hooks.slack.com.evil.com/services/x");
    await submit(user, dialog, "Add channel");

    expect(await within(dialog).findByText(SLACK_MESSAGE)).toBeInTheDocument();
    expect(store.posts).toHaveLength(0);
  });

  it("editWebhook_targetShowsSetState_neverTheUrl", async () => {
    const user = userEvent.setup();
    signedIn();
    serve();
    renderRoute(ROUTE);
    const dialog = await openEdit(user, "eng-alerts");

    expect(within(dialog).getByText("Key set")).toBeInTheDocument();
    expect(within(dialog).getByRole("button", { name: "Replace" })).toBeInTheDocument();
    // Only the name is a text box: the webhook input is not in the DOM until Replace.
    expect(within(dialog).getAllByRole("textbox")).toHaveLength(1);
    expect(within(dialog).queryByLabelText("Webhook URL")).not.toBeInTheDocument();
    expect(dialog.innerHTML).not.toContain("hooks.slack.com/services");
  });

  it("editWithoutReplacingTarget_patchesNameOnly", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serve();
    renderRoute(ROUTE);
    const dialog = await openEdit(user, "eng-alerts");

    await user.clear(within(dialog).getByLabelText("Name"));
    await user.type(within(dialog).getByLabelText("Name"), "new name");
    await submit(user, dialog, "Save");

    await waitFor(() => expect(store.patches).toHaveLength(1));
    expect(store.patches[0]).toEqual({ cid: "c2", body: { name: "new name" } });
    expect(Object.keys(store.patches[0]?.body ?? {})).not.toContain("target");
  });

  it("editKindSelect_isDisabled", async () => {
    const user = userEvent.setup();
    signedIn();
    serve();
    renderRoute(ROUTE);
    const dialog = await openEdit(user, "eng-alerts");

    expect(within(dialog).getByRole("combobox", { name: "Kind" })).toBeDisabled();
  });

  it("server400_showsErrorToast_dialogStaysOpen", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serve(channels, { post: () => HttpResponse.json(SLACK_REJECTED, { status: 400 }) });
    renderRoute(ROUTE);
    const dialog = await openAdd(user);

    await pickKind(user, dialog, "Slack");
    await user.type(within(dialog).getByLabelText("Name"), "eng-alerts");
    await user.type(within(dialog).getByLabelText("Webhook URL"), SLACK_URL);
    await submit(user, dialog, "Add channel");

    expect(await screen.findByText(SLACK_REJECTED.detail)).toBeInTheDocument();
    expect(screen.getByRole("dialog", { name: "Add notification channel" })).toBeInTheDocument();
    expect(within(dialog).getByLabelText("Name")).toHaveValue("eng-alerts");
    expect(store.posts).toHaveLength(1);
  });
});

describe("channel dialog rules and state", () => {
  it("emptyName_showsFieldError_noPost", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serve();
    renderRoute(ROUTE);
    const dialog = await openAdd(user);

    await user.type(within(dialog).getByLabelText("Email addresses"), "a@x.com");
    await submit(user, dialog, "Add channel");

    expect(await within(dialog).findByText(NAME_MESSAGE)).toBeInTheDocument();
    expect(store.posts).toHaveLength(0);
  });

  it("addEmail_emptyList_showsFieldError_noPost", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serve();
    renderRoute(ROUTE);
    const dialog = await openAdd(user);

    await user.type(within(dialog).getByLabelText("Name"), "Ops");
    await submit(user, dialog, "Add channel");

    expect(await within(dialog).findByText(TARGET_REQUIRED)).toBeInTheDocument();
    expect(store.posts).toHaveLength(0);
  });

  it("slackUrlEdgeCases_areRefusedAsTheServerRefusesThem", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serve();
    renderRoute(ROUTE);
    const dialog = await openAdd(user);
    await pickKind(user, dialog, "Slack");
    await user.type(within(dialog).getByLabelText("Name"), "eng-alerts");

    const refused = [
      "http://hooks.slack.com/services/x",
      "https://user@hooks.slack.com/services/x",
      "https://hooks.slack.com:443/services/x",
      "https://hooks.slack.com/services/",
      "https://hooks.slack.com/services/../x",
      "https://hooks.slack.com/services/%2e%2e/x",
      "https://hooks.slack.com/other/x",
      "https://hooks.slack.com/services/x y",
      "https://hooks.slack.com/services/a%2F..%2Fb",
      "https://hooks.slack.com/services/a%2F.",
      "https://hooks.slack.com/services/%2e%2e%2Fb",
      "https://hooks.slack.com/services/%zz/x",
      "https://hoo\u212As.slack.com/services/x",
      "https://hooks.slack.com/services/a?x=%zz",
      "https://hooks.slack.com/services/a?x=%",
      "https://hooks.slack.com/services/a?%2",
      "https://hooks.slack.com/services/a#frag",
    ];
    for (const url of refused) {
      await user.clear(within(dialog).getByLabelText("Webhook URL"));
      await user.type(within(dialog).getByLabelText("Webhook URL"), url);
      await submit(user, dialog, "Add channel");
      expect(await within(dialog).findByText(SLACK_MESSAGE)).toBeInTheDocument();
    }
    expect(store.posts).toHaveLength(0);
  }, LONG_LOOP);

  it("discordUrlEdgeCases_areRefusedAsTheServerRefusesThem", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serve();
    renderRoute(ROUTE);
    const dialog = await openAdd(user);
    await pickKind(user, dialog, "Discord");
    await user.type(within(dialog).getByLabelText("Name"), "docs-bot");

    const refused = [
      "http://discord.com/api/webhooks/1/abc",
      "https://user@discord.com/api/webhooks/1/abc",
      "https://discord.com:443/api/webhooks/1/abc",
      "https://discord.com/api/webhooks/",
      "https://discord.com/api/webhooks/1/../abc",
      "https://discord.com/api/webhooks/1/%2e%2e/abc",
      "https://discord.com/api/webhooks/a%2F..%2Fb",
      "https://discord.com/api/webhooks/1/%zz",
      "https://discord.c\u00f6m/api/webhooks/1/abc",
      "https://discord.com.evil.com/api/webhooks/1/abc",
    ];
    for (const url of refused) {
      await user.clear(within(dialog).getByLabelText("Webhook URL"));
      await user.type(within(dialog).getByLabelText("Webhook URL"), url);
      await submit(user, dialog, "Add channel");
      expect(await within(dialog).findByText(DISCORD_MESSAGE)).toBeInTheDocument();
    }
    expect(store.posts).toHaveLength(0);
  }, LONG_LOOP);

  it("realWebhookUrls_areAccepted", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serve();
    renderRoute(ROUTE);
    const cases = [
      { kind: "Slack", name: "eng-alerts", url: "https://hooks.slack.com/services/T0EXAMPLE/B0EXAMPLE/Not-A-Real-Token" },
      { kind: "Discord", name: "docs-bot", url: "https://discord.com/api/webhooks/1234567890123456789/AbC-dEf_gHi.jKl" },
    ];
    for (const [index, item] of cases.entries()) {
      const dialog = await openAdd(user);
      await pickKind(user, dialog, item.kind);
      await user.type(within(dialog).getByLabelText("Name"), item.name);
      await user.type(within(dialog).getByLabelText("Webhook URL"), item.url);
      await submit(user, dialog, "Add channel");

      await waitFor(() => expect(store.posts).toHaveLength(index + 1));
      expect(store.posts[index]).toMatchObject({ target: item.url });
      await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
    }
  });

  it("slackUrl_acceptsUpperCaseHostAndQuery_asTheServerDoes", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serve();
    renderRoute(ROUTE);
    const dialog = await openAdd(user);

    await pickKind(user, dialog, "Slack");
    await user.type(within(dialog).getByLabelText("Name"), "eng-alerts");
    await user.type(within(dialog).getByLabelText("Webhook URL"), "https://HOOKS.slack.com/services/T0/B0/x?thread=1");
    await submit(user, dialog, "Add channel");

    await waitFor(() => expect(store.posts).toHaveLength(1));
    expect(store.posts[0]).toMatchObject({ kind: "SLACK", target: "https://HOOKS.slack.com/services/T0/B0/x?thread=1" });
  });

  it("discordUrl_wrongPath_showsFieldError_noPost", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serve();
    renderRoute(ROUTE);
    const dialog = await openAdd(user);

    await pickKind(user, dialog, "Discord");
    await user.type(within(dialog).getByLabelText("Name"), "docs-bot");
    await user.type(within(dialog).getByLabelText("Webhook URL"), "https://discord.com/api/channels/1/abc");
    await submit(user, dialog, "Add channel");

    expect(await within(dialog).findByText(DISCORD_MESSAGE)).toBeInTheDocument();
    expect(store.posts).toHaveLength(0);
  });

  it("invalidWebhook_focusesTheTargetAndLinksTheError", async () => {
    const user = userEvent.setup();
    signedIn();
    serve();
    renderRoute(ROUTE);
    const dialog = await openAdd(user);

    await pickKind(user, dialog, "Slack");
    await user.type(within(dialog).getByLabelText("Name"), "eng-alerts");
    await submit(user, dialog, "Add channel");

    const error = await within(dialog).findByText(WEBHOOK_REQUIRED);
    const input = within(dialog).getByLabelText("Webhook URL");
    expect(input).toHaveFocus();
    expect(input).toHaveAttribute("aria-invalid", "true");
    expect(input.getAttribute("aria-describedby")?.split(" ")).toContain(error.id);
  });

  it("changingKind_clearsTheTargetAndItsError", async () => {
    const user = userEvent.setup();
    signedIn();
    serve();
    renderRoute(ROUTE);
    const dialog = await openAdd(user);

    await pickKind(user, dialog, "Slack");
    await user.type(within(dialog).getByLabelText("Webhook URL"), SLACK_URL);
    await pickKind(user, dialog, "Email");
    // The webhook never lands in the visible email input.
    expect(within(dialog).getByLabelText("Email addresses")).toHaveValue("");

    await user.type(within(dialog).getByLabelText("Email addresses"), "not-an-address");
    await submit(user, dialog, "Add channel");
    expect(await within(dialog).findByText(EMAIL_MESSAGE)).toBeInTheDocument();

    await pickKind(user, dialog, "Slack");
    expect(within(dialog).queryByText(EMAIL_MESSAGE)).not.toBeInTheDocument();
    expect(within(dialog).getByLabelText("Webhook URL")).toHaveValue("");
  });

  it("closeDropsWhatWasTyped_andNextOpenStartsEmpty", async () => {
    const user = userEvent.setup();
    signedIn();
    serve();
    renderRoute(ROUTE);

    let dialog = await openAdd(user);
    await user.type(within(dialog).getByLabelText("Name"), "scratch");
    await user.click(within(dialog).getByRole("button", { name: "Cancel" }));
    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());

    dialog = await openAdd(user);
    expect(within(dialog).getByLabelText("Name")).toHaveValue("");
    await user.click(within(dialog).getByRole("button", { name: "Cancel" }));
    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());

    dialog = await openEdit(user, "Release team");
    expect(within(dialog).getByLabelText("Name")).toHaveValue("Release team");
    await user.clear(within(dialog).getByLabelText("Name"));
    await user.type(within(dialog).getByLabelText("Name"), "typed for team");
    await user.click(within(dialog).getByRole("button", { name: "Cancel" }));
    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());

    dialog = await openEdit(user, "eng-alerts");
    expect(within(dialog).getByLabelText("Name")).toHaveValue("eng-alerts");
  });

  it("whileSaving_dialogCannotBeDismissed", async () => {
    const user = userEvent.setup();
    signedIn();
    let release!: () => void;
    const gate = new Promise<void>((resolve) => {
      release = resolve;
    });
    serve();
    // Registered after serve(), so this hold answers the POST and the store is not reached.
    server.use(
      http.post(CHANNELS_PATH, async () => {
        await gate;
        return HttpResponse.json(toResponse("held", { kind: "EMAIL", name: "Ops", target: "a@x.com", enabled: true }), { status: 201 });
      }),
    );
    renderRoute(ROUTE);
    const dialog = await openAdd(user);
    await user.type(within(dialog).getByLabelText("Name"), "Ops");
    await user.type(within(dialog).getByLabelText("Email addresses"), "a@x.com");
    await submit(user, dialog, "Add channel");

    await waitFor(() => expect(within(dialog).getByRole("button", { name: "Cancel" })).toBeDisabled());
    await user.keyboard("{Escape}");
    expect(screen.getByRole("dialog", { name: "Add notification channel" })).toBeInTheDocument();

    release();
    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
  });

  it("afterSave_noMutationInTheCacheHoldsTheUrl", async () => {
    const user = userEvent.setup();
    signedIn();
    serve();
    const router = renderRoute(ROUTE);
    const client = router.options.context.queryClient;
    const dialog = await openAdd(user);

    await pickKind(user, dialog, "Slack");
    await user.type(within(dialog).getByLabelText("Name"), "eng-alerts");
    await user.type(within(dialog).getByLabelText("Webhook URL"), SLACK_URL);
    await submit(user, dialog, "Add channel");
    expect(await screen.findByText("Channel saved")).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());

    await waitFor(() => {
      const held = JSON.stringify(client.getMutationCache().getAll().map((mutation) => mutation.state.variables ?? null));
      expect(held).not.toContain("T0/B0/x");
    });
  });

  it("failedSave_dropsTheUrlFromTheCache_andRetryFromTheSameOpenDialogWorks", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serve();
    let attempts = 0;
    // The first POST is refused. Returning nothing passes later POSTs to the store above.
    server.use(
      http.post(CHANNELS_PATH, () => {
        attempts += 1;
        return attempts === 1 ? HttpResponse.json(SLACK_REJECTED, { status: 400 }) : undefined;
      }),
    );
    const router = renderRoute(ROUTE);
    const client = router.options.context.queryClient;
    const dialog = await openAdd(user);
    await pickKind(user, dialog, "Slack");
    await user.type(within(dialog).getByLabelText("Name"), "eng-alerts");
    await user.type(within(dialog).getByLabelText("Webhook URL"), SLACK_URL);
    await submit(user, dialog, "Add channel");

    expect(await screen.findByText(SLACK_REJECTED.detail)).toBeInTheDocument();
    // The dialog stays open with what was typed.
    expect(within(dialog).getByLabelText("Webhook URL")).toHaveValue(SLACK_URL);
    await waitFor(() => {
      const held = JSON.stringify(client.getMutationCache().getAll().map((mutation) => mutation.state.variables ?? null));
      expect(held).not.toContain("T0/B0/x");
    });

    await submit(user, dialog, "Add channel");
    expect(await screen.findByText("Channel saved")).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
    expect(attempts).toBe(2);
    expect(store.posts).toHaveLength(1);
    expect(store.posts[0]).toMatchObject({ target: SLACK_URL });
  });

  it("failedEdit_replacingTheWebhook_dropsTheUrlFromTheCache", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serve();
    const replaced = "https://hooks.slack.com/services/T9/B9/replaced";
    let attempts = 0;
    // The first PATCH is refused. Returning nothing passes the retry to the store above.
    server.use(
      http.patch(CHANNEL_PATH, () => {
        attempts += 1;
        return attempts === 1 ? HttpResponse.json(SLACK_REJECTED, { status: 400 }) : undefined;
      }),
    );
    const router = renderRoute(ROUTE);
    const client = router.options.context.queryClient;
    const dialog = await openEdit(user, "eng-alerts");
    await user.click(within(dialog).getByRole("button", { name: "Replace" }));
    await user.type(within(dialog).getByLabelText("Webhook URL"), replaced);
    await submit(user, dialog, "Save");

    expect(await screen.findByText(SLACK_REJECTED.detail)).toBeInTheDocument();
    expect(within(dialog).getByLabelText("Webhook URL")).toHaveValue(replaced);
    await waitFor(() => {
      const held = JSON.stringify(client.getMutationCache().getAll().map((mutation) => mutation.state.variables ?? null));
      expect(held).not.toContain("T9/B9/replaced");
    });

    await submit(user, dialog, "Save");
    expect(await screen.findByText("Channel saved")).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
    expect(store.patches).toHaveLength(1);
    expect(store.patches[0]).toEqual({ cid: "c2", body: { target: replaced } });
  });

  it("doubleSubmit_sendsOneRequest", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serve();
    let arrivals = 0;
    let release!: () => void;
    const gate = new Promise<void>((resolve) => {
      release = resolve;
    });
    server.use(
      http.post(CHANNELS_PATH, async ({ request }) => {
        arrivals += 1;
        const body = (await request.json()) as Record<string, unknown>;
        await gate;
        store.posts.push(body);
        return HttpResponse.json(toResponse("held", body), { status: 201 });
      }),
    );
    renderRoute(ROUTE);
    const dialog = await openAdd(user);
    await pickKind(user, dialog, "Slack");
    await user.type(within(dialog).getByLabelText("Name"), "eng-alerts");
    await user.type(within(dialog).getByLabelText("Webhook URL"), SLACK_URL);

    // Two clicks on Save, then a submit of the form itself. user-event's Enter only finds a submit button inside the
    // form, and this one is in the footer (a real browser does submit), so the form's submit event stands in for Enter.
    await user.dblClick(within(dialog).getByRole("button", { name: "Add channel" }));
    const form = dialog.querySelector("form");
    if (form === null) throw new Error("the dialog has no form");
    fireEvent.submit(form);
    await waitFor(() => expect(arrivals).toBe(1));
    // Give any second submit time to reach the request.
    await new Promise((resolve) => setTimeout(resolve, 100));
    expect(arrivals).toBe(1);

    release();
    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
    expect(store.posts).toHaveLength(1);
  });

  it("replaceWebhook_validatesTheNewUrl_andSendsIt", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serve();
    renderRoute(ROUTE);
    const dialog = await openEdit(user, "eng-alerts");

    await user.click(within(dialog).getByRole("button", { name: "Replace" }));
    await user.type(within(dialog).getByLabelText("Webhook URL"), "https://hooks.slack.com.evil.com/services/x");
    await submit(user, dialog, "Save");
    expect(await within(dialog).findByText(SLACK_MESSAGE)).toBeInTheDocument();
    expect(store.patches).toHaveLength(0);

    await user.clear(within(dialog).getByLabelText("Webhook URL"));
    await user.type(within(dialog).getByLabelText("Webhook URL"), SLACK_URL);
    await submit(user, dialog, "Save");

    await waitFor(() => expect(store.patches).toHaveLength(1));
    expect(store.patches[0]?.body).toEqual({ target: SLACK_URL });
  });

  it("editNothingChanged_sendsNoRequest_andCloses", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serve();
    renderRoute(ROUTE);
    const dialog = await openEdit(user, "Release team");

    // The stored list has a space after the comma; the same list normalised is not a change.
    await submit(user, dialog, "Save");

    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
    expect(store.patches).toHaveLength(0);
  });

  it("editEmail_changedList_sendsTheNormalisedList", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serve();
    renderRoute(ROUTE);
    const dialog = await openEdit(user, "Release team");

    await user.type(within(dialog).getByLabelText("Email addresses"), ", new@example.test");
    await submit(user, dialog, "Save");

    await waitFor(() => expect(store.patches).toHaveLength(1));
    expect(store.patches[0]).toEqual({ cid: "c1", body: { target: "team@example.test,ops@example.test,new@example.test" } });
  });

  it("editEnabled_sendsOnlyEnabled", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serve();
    renderRoute(ROUTE);
    const dialog = await openEdit(user, "eng-alerts");

    await user.click(within(dialog).getByRole("checkbox", { name: "Enabled" }));
    await submit(user, dialog, "Save");

    await waitFor(() => expect(store.patches).toHaveLength(1));
    expect(store.patches[0]).toEqual({ cid: "c2", body: { enabled: false } });
  });

  it("afterTheFirstAdd_focusGoesToTheChannelsHeading", async () => {
    const user = userEvent.setup();
    signedIn();
    serve([]);
    renderRoute(ROUTE);
    expect(await screen.findByText("No notification channels yet")).toBeInTheDocument();

    const dialog = await openAdd(user);
    await user.type(within(dialog).getByLabelText("Name"), "Ops");
    await user.type(within(dialog).getByLabelText("Email addresses"), "a@x.com");
    await submit(user, dialog, "Add channel");

    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
    await waitFor(() => expect(screen.getByRole("heading", { name: "Channels", level: 2 })).toHaveFocus());
  });

  it("cancelledAdd_focusReturnsToAddChannel", async () => {
    const user = userEvent.setup();
    signedIn();
    serve();
    renderRoute(ROUTE);

    const dialog = await openAdd(user);
    await user.click(within(dialog).getByRole("button", { name: "Cancel" }));

    await waitFor(() => expect(screen.getByRole("button", { name: "Add channel" })).toHaveFocus());
  });

  it("cancelledEdit_focusReturnsToTheRowsEditButton", async () => {
    const user = userEvent.setup();
    signedIn();
    serve();
    renderRoute(ROUTE);

    const dialog = await openEdit(user, "eng-alerts");
    await user.click(within(dialog).getByRole("button", { name: "Cancel" }));

    await waitFor(() => expect(screen.getByRole("button", { name: "Edit eng-alerts" })).toHaveFocus());
  });
});
