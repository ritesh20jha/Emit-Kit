import { screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import type { components } from "@/lib/api/generated/schema";
import { qk } from "@/lib/api/queryKeys";
import { defaultMe } from "@/test/msw/handlers/me";
import { server } from "@/test/msw/server";
import { renderRoute, stubViewport } from "@/test/renderRoute";
import { stubRadixSelectApis } from "@/test/spec-source-dom";
import { toast } from "@/ui";

type ChannelResponse = components["schemas"]["ChannelResponse"];
type RuleDto = components["schemas"]["RuleDto"];
type MeResponse = components["schemas"]["MeResponse"];
type Role = components["schemas"]["Role"];

const ME_PATH = "/api/v1/me";
const CHANNELS_PATH = "/api/v1/orgs/:orgId/notification-channels";
const RULES_PATH = "/api/v1/orgs/:orgId/notification-rules";
const PROJECTS_PATH = "/api/v1/orgs/:orgId/projects";
const ROUTE = "/orgs/org1/settings/notifications";
const SERVER_FAILURE = { type: "about:blank", title: "Storage", status: 500, code: "STORAGE_ERROR" };
const SAVE_FAILED = { ...SERVER_FAILURE, detail: "The rules could not be saved." };

const EVENT_NAMES = [
  "Run failed",
  "Run succeeded",
  "Pull request opened",
  "Release tagged",
  "Approval required",
  "Publish failed",
  "Publish succeeded",
];

const eng: ChannelResponse = {
  id: "ch1",
  kind: "SLACK",
  name: "eng-alerts",
  enabled: true,
  target: "hooks.slack.com/…",
  lastError: null,
  lastErrorAt: null,
  createdAt: "2026-11-02T10:00:00Z",
};
const release: ChannelResponse = {
  id: "ch2",
  kind: "EMAIL",
  name: "Release team",
  enabled: true,
  target: "team@example.test",
  lastError: null,
  lastErrorAt: null,
  createdAt: "2026-11-01T10:00:00Z",
};
const channels = [eng, release];

const projects = [
  { id: "p1", repoFullName: "acme/billing-api", currentVersion: null, lastRunAt: null, lastRunStatus: null },
  { id: "p2", repoFullName: "acme/payments-sdk", currentVersion: null, lastRunAt: null, lastRunStatus: null },
];

/** Every request the page sends, as "METHOD /path". */
let requests: string[] = [];

Element.prototype.hasPointerCapture = () => false;
Element.prototype.releasePointerCapture = () => {};
Element.prototype.scrollIntoView = () => {};
globalThis.ResizeObserver ??= class {
  observe() {}
  unobserve() {}
  disconnect() {}
} as unknown as typeof ResizeObserver;

function signedIn(role: Role = "ADMIN") {
  const me: MeResponse = {
    ...defaultMe,
    orgs: [{ orgId: "org1", name: "Acme", slug: "acme", isPersonal: false, role }],
    features: ["NOTIFICATIONS"],
  };
  server.use(http.get(ME_PATH, () => HttpResponse.json(me)));
}

/** Serves the channels as they are now, so a test can change them and refetch. */
function serveChannels(rows: ChannelResponse[] = channels) {
  const store = { rows: [...rows] };
  server.use(http.get(CHANNELS_PATH, () => HttpResponse.json(store.rows)));
  return store;
}

/** Serves the rules as they are now, and records each PUT body. */
function serveRules(initial: RuleDto[] = []) {
  const store = { rules: [...initial], puts: [] as RuleDto[][] };
  server.use(
    http.get(RULES_PATH, () => HttpResponse.json(store.rules)),
    http.put(RULES_PATH, async ({ request }) => {
      const body = (await request.json()) as RuleDto[];
      store.puts.push(body);
      store.rules = body;
      return HttpResponse.json(body);
    }),
  );
  return store;
}

function serveProjects() {
  server.use(
    http.get(PROJECTS_PATH, () => HttpResponse.json({ items: projects, nextCursor: null })),
  );
}

function rule(event: RuleDto["event"], projectId: string | null, channelId: string): RuleDto {
  return { event, projectId, channelId };
}

/** The rules as sorted strings, so a test compares sets and not orders. */
function asSet(rules: RuleDto[]): string[] {
  return rules.map((item) => `${item.event} ${item.projectId ?? "all"} ${item.channelId}`).sort();
}

function rulesRequests(): string[] {
  return requests.filter((line) => line.endsWith("/notification-rules"));
}

function cell(event: string, channel: string): HTMLElement {
  return screen.getByRole("checkbox", { name: `${event} via ${channel}` });
}

async function pickScope(user: ReturnType<typeof userEvent.setup>, name: string) {
  await user.click(await screen.findByRole("combobox", { name: "Rules scope" }));
  await user.click(await screen.findByRole("option", { name }));
}

beforeEach(() => {
  stubViewport();
  stubRadixSelectApis();
  requests = [];
  serveProjects();
  server.events.on("request:start", ({ request }) => {
    requests.push(`${request.method} ${new URL(request.url).pathname}`);
  });
});

afterEach(() => {
  server.events.removeAllListeners();
  toast.dismiss();
});

describe("notification rules matrix", () => {
  it("matrix_rowPerEvent_columnPerChannel", async () => {
    signedIn();
    serveChannels();
    serveRules();
    renderRoute(ROUTE);

    const table = await screen.findByRole("table", { name: "Notification rules" });
    const rowHeaders = within(table).getAllByRole("rowheader");
    expect(rowHeaders.map((header) => header.textContent)).toEqual(EVENT_NAMES);
    expect(within(table).getAllByRole("columnheader").slice(1).map((header) => header.textContent)).toEqual([
      "eng-alerts",
      "Release team",
    ]);
    expect(within(table).getAllByRole("checkbox")).toHaveLength(14);
  });

  it("tickCell_thenSave_putsFullArray", async () => {
    const user = userEvent.setup();
    signedIn();
    serveChannels();
    const store = serveRules();
    renderRoute(ROUTE);
    await screen.findByRole("table", { name: "Notification rules" });

    await user.click(cell("Run failed", "eng-alerts"));
    await user.click(screen.getByRole("button", { name: "Save rules" }));

    await waitFor(() => expect(store.puts).toHaveLength(1));
    expect(store.puts[0]).toEqual([rule("RUN_FAILED", null, "ch1")]);
  });

  it("projectScope_showsOnlyRulesForThatProject_andSaveKeepsOtherScopes", async () => {
    const user = userEvent.setup();
    signedIn();
    serveChannels();
    const store = serveRules([rule("RUN_FAILED", null, "ch1"), rule("RUN_FAILED", "p1", "ch2")]);
    renderRoute(ROUTE);
    await screen.findByRole("table", { name: "Notification rules" });

    expect(cell("Run failed", "eng-alerts")).toBeChecked();
    expect(cell("Run failed", "Release team")).not.toBeChecked();

    await pickScope(user, "acme/billing-api");
    expect(cell("Run failed", "eng-alerts")).not.toBeChecked();
    expect(cell("Run failed", "Release team")).toBeChecked();
    expect(screen.getByText("Rules for all projects also apply.")).toBeInTheDocument();

    await user.click(cell("Run succeeded", "eng-alerts"));
    await user.click(screen.getByRole("button", { name: "Save rules" }));
    await waitFor(() => expect(store.puts).toHaveLength(1));
    expect(asSet(store.puts[0] ?? [])).toEqual(
      asSet([
        rule("RUN_FAILED", null, "ch1"),
        rule("RUN_FAILED", "p1", "ch2"),
        rule("RUN_SUCCEEDED", "p1", "ch1"),
      ]),
    );
  });

  it("allProjectsScope_hidesTheAllProjectsNote", async () => {
    signedIn();
    serveChannels();
    serveRules();
    renderRoute(ROUTE);
    await screen.findByRole("table", { name: "Notification rules" });

    expect(screen.queryByText("Rules for all projects also apply.")).not.toBeInTheDocument();
  });

  it("noChannels_showsEmptyStatePointingToAddChannel", async () => {
    const user = userEvent.setup();
    signedIn();
    serveChannels([]);
    serveRules();
    renderRoute(ROUTE);

    const rules = await screen.findByRole("region", { name: "Rules" });
    expect(within(rules).getByText("Add a channel to choose who gets each event.")).toBeInTheDocument();
    expect(requests.some((line) => line.endsWith("/notification-rules"))).toBe(false);

    await user.click(within(rules).getByRole("button", { name: "Add channel" }));
    expect(await screen.findByRole("dialog", { name: "Add notification channel" })).toBeInTheDocument();
  });

  it("noChannels_addChannelFocusReturnsToItsButton", async () => {
    const user = userEvent.setup();
    signedIn();
    serveChannels([]);
    serveRules();
    renderRoute(ROUTE);

    const rules = await screen.findByRole("region", { name: "Rules" });
    const add = within(rules).getByRole("button", { name: "Add channel" });
    await user.click(add);
    await user.click(within(await screen.findByRole("dialog")).getByRole("button", { name: "Cancel" }));

    await waitFor(() => expect(add).toHaveFocus());
  });

  it("saving_disablesSaveButtonAndCheckboxes_andSendsOnePut", async () => {
    const user = userEvent.setup();
    signedIn();
    serveChannels();
    let release!: () => void;
    const gate = new Promise<void>((resolve) => {
      release = resolve;
    });
    const puts: RuleDto[][] = [];
    server.use(
      http.get(RULES_PATH, () => HttpResponse.json([])),
      http.put(RULES_PATH, async ({ request }) => {
        puts.push((await request.json()) as RuleDto[]);
        await gate;
        return HttpResponse.json(puts[0] ?? []);
      }),
    );
    renderRoute(ROUTE);
    await screen.findByRole("table", { name: "Notification rules" });

    await user.click(cell("Run failed", "eng-alerts"));
    const save = screen.getByRole("button", { name: "Save rules" });
    await user.dblClick(save);

    await waitFor(() => expect(puts).toHaveLength(1));
    expect(save).toHaveAttribute("aria-busy", "true");
    expect(save).toHaveAttribute("aria-disabled", "true");
    expect(cell("Run failed", "eng-alerts")).toBeDisabled();
    expect(cell("Run failed", "Release team")).toBeDisabled();

    release();
    await waitFor(() => expect(save).not.toHaveAttribute("aria-busy"));
    expect(puts).toHaveLength(1);
  });

  it("rulesError_showsErrorStateWithRetry", async () => {
    const user = userEvent.setup();
    signedIn();
    serveChannels();
    let calls = 0;
    server.use(
      http.get(RULES_PATH, () => {
        calls += 1;
        return calls === 1 ? HttpResponse.json(SERVER_FAILURE, { status: 500 }) : HttpResponse.json([]);
      }),
    );
    renderRoute(ROUTE);

    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent("STORAGE_ERROR");
    await user.click(within(alert).getByRole("button", { name: "Retry" }));

    expect(await screen.findByRole("table", { name: "Notification rules" })).toBeInTheDocument();
    expect(calls).toBe(2);
  });

  it("rulesLoading_showsSkeleton", async () => {
    signedIn();
    serveChannels();
    server.use(http.get(RULES_PATH, () => new Promise<never>(() => {})));
    renderRoute(ROUTE);

    const busy = (await screen.findByText("Loading notification rules…")).closest("[aria-busy]");
    expect(busy).toHaveAttribute("aria-busy", "true");
    expect(screen.queryByRole("table", { name: "Notification rules" })).not.toBeInTheDocument();
  });

  it("rules403_showsNoAccessState", async () => {
    signedIn();
    serveChannels();
    server.use(
      http.get(RULES_PATH, () =>
        HttpResponse.json({ type: "about:blank", title: "Forbidden", status: 403, code: "FORBIDDEN" }, { status: 403 }),
      ),
    );
    renderRoute(ROUTE);

    expect(
      await screen.findByText("You need admin access to manage notification channels. Ask an org admin."),
    ).toBeInTheDocument();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
    expect(screen.queryByRole("table", { name: "Notification rules" })).not.toBeInTheDocument();
  });

  it("saveRejectedForADeletedProject_reloadsTheOptions_fallsBackToAll_andTheNextSaveSucceeds", async () => {
    const user = userEvent.setup();
    signedIn();
    serveChannels();
    let list = projects;
    let projectReads = 0;
    // The server holds no rule for the deleted project; this page still caches one, and sends it.
    let serverRules: RuleDto[] = [rule("RUN_FAILED", "p2", "ch1")];
    const puts: RuleDto[][] = [];
    server.use(
      http.get(PROJECTS_PATH, () => {
        projectReads += 1;
        return HttpResponse.json({ items: list, nextCursor: null });
      }),
      http.get(RULES_PATH, () => HttpResponse.json(serverRules)),
      http.put(RULES_PATH, async ({ request }) => {
        const body = (await request.json()) as RuleDto[];
        puts.push(body);
        if (body.some((item) => item.projectId !== null && item.projectId !== "p1")) {
          return HttpResponse.json(
            { type: "about:blank", title: "Invalid", status: 400, code: "VALIDATION_FAILED", detail: "A project in the rules is unknown." },
            { status: 400 },
          );
        }
        serverRules = body;
        return HttpResponse.json(body);
      }),
    );
    renderRoute(ROUTE);
    await screen.findByRole("table", { name: "Notification rules" });

    await pickScope(user, "acme/payments-sdk");
    await user.click(cell("Run succeeded", "eng-alerts"));
    list = projects.slice(0, 1);
    serverRules = [];
    await user.click(screen.getByRole("button", { name: "Save rules" }));

    expect(await screen.findByText("A project in the rules is unknown.")).toBeInTheDocument();
    await waitFor(() => expect(projectReads).toBe(2));
    await waitFor(() => expect(screen.getByRole("combobox", { name: "Rules scope" })).toHaveTextContent("All projects"));

    await user.click(cell("Run failed", "eng-alerts"));
    await user.click(screen.getByRole("button", { name: "Save rules" }));
    await waitFor(() => expect(puts).toHaveLength(2));
    expect(asSet(puts[1] ?? [])).toEqual(asSet([rule("RUN_FAILED", null, "ch1")]));
    await waitFor(() => expect(screen.getByRole("button", { name: "Save rules" })).toHaveAttribute("aria-disabled", "true"));
  });

  it("projectListFails_allProjectsStillWorks_andRetryIsOffered", async () => {
    const user = userEvent.setup();
    signedIn();
    serveChannels();
    const store = serveRules([rule("RUN_FAILED", null, "ch1")]);
    let calls = 0;
    server.use(
      http.get(PROJECTS_PATH, () => {
        calls += 1;
        return calls === 1 ? HttpResponse.json(SERVER_FAILURE, { status: 500 }) : HttpResponse.json({ items: projects, nextCursor: null });
      }),
    );
    renderRoute(ROUTE);
    await screen.findByRole("table", { name: "Notification rules" });

    expect(await screen.findByText("Couldn't load projects.")).toBeInTheDocument();
    expect(cell("Run failed", "eng-alerts")).toBeChecked();
    await user.click(cell("Run succeeded", "eng-alerts"));
    await user.click(screen.getByRole("button", { name: "Save rules" }));
    await waitFor(() => expect(store.puts).toHaveLength(1));
    expect(asSet(store.puts[0] ?? [])).toEqual(asSet([rule("RUN_FAILED", null, "ch1"), rule("RUN_SUCCEEDED", null, "ch1")]));

    await user.click(screen.getByRole("button", { name: "Retry loading projects" }));
    await waitFor(() => expect(calls).toBe(2));
  });

  it("edits_surviveARefetch_andSaveSendsTheServerRulesWithTheEdits", async () => {
    const user = userEvent.setup();
    signedIn();
    serveChannels();
    const store = serveRules([]);
    const router = renderRoute(ROUTE);
    const queryClient = router.options.context.queryClient;
    await screen.findByRole("table", { name: "Notification rules" });

    await user.click(cell("Run failed", "eng-alerts"));
    // Another admin adds a rule while the edit is unsaved.
    store.rules = [rule("RELEASE_TAGGED", null, "ch2")];
    await queryClient.invalidateQueries({ queryKey: qk.notifications.rules("org1") });
    await waitFor(() => expect(cell("Release tagged", "Release team")).toBeChecked());
    expect(cell("Run failed", "eng-alerts")).toBeChecked();

    await user.click(screen.getByRole("button", { name: "Save rules" }));
    await waitFor(() => expect(store.puts).toHaveLength(1));
    expect(asSet(store.puts[0] ?? [])).toEqual(asSet([rule("RELEASE_TAGGED", null, "ch2"), rule("RUN_FAILED", null, "ch1")]));
  });

  it("deletedChannel_itsRulesAreNotSavedAfterTheDelete_evenIfTheRulesReadFails", async () => {
    const user = userEvent.setup();
    signedIn();
    const channelStore = serveChannels();
    server.use(
      http.delete("/api/v1/orgs/:orgId/notification-channels/:cid", ({ params }) => {
        channelStore.rows = channelStore.rows.filter((row) => row.id !== params.cid);
        return new HttpResponse(null, { status: 204 });
      }),
    );
    const store = serveRules([rule("RUN_FAILED", null, "ch1"), rule("RUN_FAILED", null, "ch2")]);
    // The read after the delete fails, so the cache can only lose ch2's rules by the local removal.
    let reads = 0;
    server.use(
      http.get(RULES_PATH, () => {
        reads += 1;
        if (reads >= 2) return HttpResponse.json(SERVER_FAILURE, { status: 500 });
        return HttpResponse.json(store.rules);
      }),
    );
    renderRoute(ROUTE);
    await screen.findByRole("table", { name: "Notification rules" });

    await user.click(screen.getByRole("button", { name: "Delete Release team" }));
    await user.click(within(await screen.findByRole("dialog")).getByRole("button", { name: "Delete channel" }));
    await waitFor(() => expect(screen.queryByRole("columnheader", { name: "Release team" })).not.toBeInTheDocument());
    await waitFor(() => expect(reads).toBe(2));

    await user.click(cell("Pull request opened", "eng-alerts"));
    await user.click(screen.getByRole("button", { name: "Save rules" }));
    await waitFor(() => expect(store.puts).toHaveLength(1));
    expect(asSet(store.puts[0] ?? [])).toEqual(asSet([rule("RUN_FAILED", null, "ch1"), rule("PR_OPENED", null, "ch1")]));
  });

  it("ruleForAnUnknownChannel_isPreservedOnSave_andDoesNotEnableSave", async () => {
    const user = userEvent.setup();
    signedIn();
    serveChannels();
    const store = serveRules([rule("RUN_FAILED", null, "ch1"), rule("RUN_FAILED", null, "ch9")]);
    renderRoute(ROUTE);
    await screen.findByRole("table", { name: "Notification rules" });

    expect(screen.getByRole("button", { name: "Save rules" })).toHaveAttribute("aria-disabled", "true");
    await user.click(cell("Pull request opened", "eng-alerts"));
    await user.click(screen.getByRole("button", { name: "Save rules" }));

    await waitFor(() => expect(store.puts).toHaveLength(1));
    expect(asSet(store.puts[0] ?? [])).toEqual(
      asSet([rule("RUN_FAILED", null, "ch1"), rule("RUN_FAILED", null, "ch9"), rule("PR_OPENED", null, "ch1")]),
    );
  });

  it("ruleForAProjectOutsideTheOptions_isPreservedOnSave", async () => {
    const user = userEvent.setup();
    signedIn();
    serveChannels();
    const store = serveRules([rule("RUN_FAILED", "p9", "ch1")]);
    renderRoute(ROUTE);
    await screen.findByRole("table", { name: "Notification rules" });

    await user.click(cell("Run succeeded", "eng-alerts"));
    await user.click(screen.getByRole("button", { name: "Save rules" }));

    await waitFor(() => expect(store.puts).toHaveLength(1));
    expect(asSet(store.puts[0] ?? [])).toEqual(asSet([rule("RUN_FAILED", "p9", "ch1"), rule("RUN_SUCCEEDED", null, "ch1")]));
  });

  it("tickThenUntick_leavesSaveDisabled", async () => {
    const user = userEvent.setup();
    signedIn();
    serveChannels();
    serveRules();
    renderRoute(ROUTE);
    await screen.findByRole("table", { name: "Notification rules" });

    await user.click(cell("Run failed", "eng-alerts"));
    expect(screen.getByRole("button", { name: "Save rules" })).not.toHaveAttribute("aria-disabled", "true");
    await user.click(cell("Run failed", "eng-alerts"));

    expect(cell("Run failed", "eng-alerts")).not.toBeChecked();
    expect(screen.getByRole("button", { name: "Save rules" })).toHaveAttribute("aria-disabled", "true");
  });

  it("editsSurviveAScopeSwitch", async () => {
    const user = userEvent.setup();
    signedIn();
    serveChannels();
    const store = serveRules();
    renderRoute(ROUTE);
    await screen.findByRole("table", { name: "Notification rules" });

    await user.click(cell("Run failed", "eng-alerts"));
    await pickScope(user, "acme/billing-api");
    await user.click(cell("Run succeeded", "eng-alerts"));
    await pickScope(user, "All projects");

    expect(cell("Run failed", "eng-alerts")).toBeChecked();
    expect(cell("Run succeeded", "eng-alerts")).not.toBeChecked();
    await user.click(screen.getByRole("button", { name: "Save rules" }));
    await waitFor(() => expect(store.puts).toHaveLength(1));
    expect(asSet(store.puts[0] ?? [])).toEqual(
      asSet([rule("RUN_FAILED", null, "ch1"), rule("RUN_SUCCEEDED", "p1", "ch1")]),
    );
  });

  it("editThatARefetchMadeRedundant_isDroppedNotReplayed", async () => {
    const user = userEvent.setup();
    signedIn();
    serveChannels();
    const store = serveRules([]);
    const router = renderRoute(ROUTE);
    const queryClient = router.options.context.queryClient;
    await screen.findByRole("table", { name: "Notification rules" });

    await user.click(cell("Run failed", "eng-alerts"));
    // Another admin saves the same rule, so the edit now matches the server.
    store.rules = [rule("RUN_FAILED", null, "ch1")];
    await queryClient.invalidateQueries({ queryKey: qk.notifications.rules("org1") });
    await waitFor(() => expect(cell("Run failed", "eng-alerts")).toBeChecked());
    // Then the rule is removed again; the old edit must not come back.
    store.rules = [];
    await queryClient.invalidateQueries({ queryKey: qk.notifications.rules("org1") });

    await waitFor(() => expect(cell("Run failed", "eng-alerts")).not.toBeChecked());
    expect(screen.getByRole("button", { name: "Save rules" })).toHaveAttribute("aria-disabled", "true");
  });

  it("lateRulesRead_afterASuccessfulSave_doesNotOverwriteTheSavedRules", async () => {
    const user = userEvent.setup();
    signedIn();
    serveChannels();
    const store = serveRules([]);
    let reads = 0;
    let release!: () => void;
    const gate = new Promise<void>((resolve) => {
      release = resolve;
    });
    server.use(
      http.get(RULES_PATH, async () => {
        reads += 1;
        const snapshot = [...store.rules];
        // The read started before the save: it answers late, with the list from before the save.
        if (reads === 2) await gate;
        return HttpResponse.json(snapshot);
      }),
    );
    const router = renderRoute(ROUTE);
    const queryClient = router.options.context.queryClient;
    await screen.findByRole("table", { name: "Notification rules" });

    await user.click(cell("Run failed", "eng-alerts"));
    void queryClient.invalidateQueries({ queryKey: qk.notifications.rules("org1") });
    await waitFor(() => expect(reads).toBe(2));
    await user.click(screen.getByRole("button", { name: "Save rules" }));
    await waitFor(() => expect(screen.getByRole("button", { name: "Save rules" })).toHaveAttribute("aria-disabled", "true"));

    release();
    await new Promise((resolve) => setTimeout(resolve, 50));
    expect(cell("Run failed", "eng-alerts")).toBeChecked();
    expect(screen.getByRole("button", { name: "Save rules" })).toHaveAttribute("aria-disabled", "true");
  });

  it("saveFails_refetchesChannelsAndRules_andKeepsTheEdits", async () => {
    const user = userEvent.setup();
    signedIn();
    let channelReads = 0;
    let ruleReads = 0;
    server.use(
      http.get(CHANNELS_PATH, () => {
        channelReads += 1;
        return HttpResponse.json(channels);
      }),
      http.get(RULES_PATH, () => {
        ruleReads += 1;
        return HttpResponse.json([]);
      }),
      http.put(RULES_PATH, () => HttpResponse.json(SAVE_FAILED, { status: 500 })),
    );
    renderRoute(ROUTE);
    await screen.findByRole("table", { name: "Notification rules" });
    expect([channelReads, ruleReads]).toEqual([1, 1]);

    await user.click(cell("Run failed", "eng-alerts"));
    await user.click(screen.getByRole("button", { name: "Save rules" }));

    expect(await screen.findByText(SAVE_FAILED.detail)).toBeInTheDocument();
    await waitFor(() => expect([channelReads, ruleReads]).toEqual([2, 2]));
    expect(cell("Run failed", "eng-alerts")).toBeChecked();
  });

  it("projectScopeLeavesTheOptions_fallsBackToAll_andDropsItsEdits", async () => {
    const user = userEvent.setup();
    signedIn();
    serveChannels();
    serveRules();
    let list = projects;
    server.use(http.get(PROJECTS_PATH, () => HttpResponse.json({ items: list, nextCursor: null })));
    const router = renderRoute(ROUTE);
    const queryClient = router.options.context.queryClient;
    await screen.findByRole("table", { name: "Notification rules" });

    await pickScope(user, "acme/billing-api");
    await user.click(cell("Run succeeded", "eng-alerts"));
    list = projects.slice(1);
    await queryClient.invalidateQueries({ queryKey: qk.projects.options("org1") });

    await waitFor(() => expect(screen.getByRole("combobox", { name: "Rules scope" })).toHaveTextContent("All projects"));
    expect(cell("Run succeeded", "eng-alerts")).not.toBeChecked();
    expect(screen.getByRole("button", { name: "Save rules" })).toHaveAttribute("aria-disabled", "true");
  });

  it("projectsRefetchFails_keepsTheScopeAndItsEdits", async () => {
    const user = userEvent.setup();
    signedIn();
    serveChannels();
    serveRules();
    let calls = 0;
    server.use(
      http.get(PROJECTS_PATH, () => {
        calls += 1;
        return calls === 1
          ? HttpResponse.json({ items: projects, nextCursor: null })
          : HttpResponse.json(SERVER_FAILURE, { status: 500 });
      }),
    );
    const router = renderRoute(ROUTE);
    const queryClient = router.options.context.queryClient;
    await screen.findByRole("table", { name: "Notification rules" });

    await pickScope(user, "acme/billing-api");
    await user.click(cell("Run succeeded", "eng-alerts"));
    await queryClient.invalidateQueries({ queryKey: qk.projects.options("org1") });

    await waitFor(() => expect(screen.getByText("Couldn't load projects.")).toBeInTheDocument());
    expect(screen.getByRole("combobox", { name: "Rules scope" })).toHaveTextContent("acme/billing-api");
    expect(cell("Run succeeded", "eng-alerts")).toBeChecked();
  });

  it("focusStaysOnSave_whileThePutIsPending", async () => {
    const user = userEvent.setup();
    signedIn();
    serveChannels();
    serveRules();
    let release!: () => void;
    const gate = new Promise<void>((resolve) => {
      release = resolve;
    });
    const puts: RuleDto[][] = [];
    server.use(
      http.put(RULES_PATH, async ({ request }) => {
        puts.push((await request.json()) as RuleDto[]);
        await gate;
        return HttpResponse.json(puts[0] ?? []);
      }),
    );
    renderRoute(ROUTE);
    await screen.findByRole("table", { name: "Notification rules" });

    await user.click(cell("Run failed", "eng-alerts"));
    const save = screen.getByRole("button", { name: "Save rules" });
    await user.click(save);
    await waitFor(() => expect(puts).toHaveLength(1));
    expect(save).toHaveFocus();

    release();
    await waitFor(() => expect(save).not.toHaveAttribute("aria-busy"));
  });

  it("disabledChannel_isMarkedDisabledInItsColumnHeader_andItsCellsKeepTheirNames", async () => {
    signedIn();
    serveChannels([eng, { ...release, enabled: false }]);
    serveRules();
    renderRoute(ROUTE);
    const table = await screen.findByRole("table", { name: "Notification rules" });

    const header = within(table).getByRole("columnheader", { name: /Release team/ });
    expect(within(header).getByText("Disabled")).toBeInTheDocument();
    expect(within(table).getAllByText("Disabled")).toHaveLength(1);
    expect(within(table).getByRole("columnheader", { name: /eng-alerts/ })).not.toHaveTextContent("Disabled");
    expect(cell("Run failed", "Release team")).toBeInTheDocument();
  });

  it("eventHeaders_doNotBreakMidWord", async () => {
    signedIn();
    serveChannels();
    serveRules();
    renderRoute(ROUTE);
    const table = await screen.findByRole("table", { name: "Notification rules" });

    const header = within(table).getByRole("rowheader", { name: "Run succeeded" });
    expect(header).toHaveClass("whitespace-nowrap");
    expect(header).not.toHaveClass("wrap-anywhere");
  });

  it("saveFails_toastsAndKeepsTheEdits", async () => {
    const user = userEvent.setup();
    signedIn();
    serveChannels();
    serveRules();
    server.use(http.put(RULES_PATH, () => HttpResponse.json(SAVE_FAILED, { status: 500 })));
    renderRoute(ROUTE);
    await screen.findByRole("table", { name: "Notification rules" });

    await user.click(cell("Run failed", "eng-alerts"));
    await user.click(screen.getByRole("button", { name: "Save rules" }));

    expect(await screen.findByText(SAVE_FAILED.detail)).toBeInTheDocument();
    expect(cell("Run failed", "eng-alerts")).toBeChecked();
    expect(screen.getByRole("button", { name: "Save rules" })).not.toHaveAttribute("aria-disabled", "true");
  });

  it("saveSucceeds_putsTheResponseInTheCache_andDropsTheEdits", async () => {
    const user = userEvent.setup();
    signedIn();
    serveChannels();
    serveRules();
    renderRoute(ROUTE);
    await screen.findByRole("table", { name: "Notification rules" });

    await user.click(cell("Run failed", "eng-alerts"));
    await user.click(screen.getByRole("button", { name: "Save rules" }));

    // Save stays focusable after a save, so the keyboard user keeps their place.
    const save = screen.getByRole("button", { name: "Save rules" });
    await waitFor(() => expect(save).toHaveAttribute("aria-disabled", "true"));
    expect(save).not.toBeDisabled();
    expect(save).toHaveFocus();
    expect(cell("Run failed", "eng-alerts")).toBeChecked();
    expect(rulesRequests()).toEqual(["GET /api/v1/orgs/org1/notification-rules", "PUT /api/v1/orgs/org1/notification-rules"]);
  });

  it("saveWithNothingChanged_isAriaDisabled_keepsFocus_andSendsNothing", async () => {
    const user = userEvent.setup();
    signedIn();
    serveChannels();
    const store = serveRules([rule("RUN_FAILED", null, "ch1")]);
    renderRoute(ROUTE);
    await screen.findByRole("table", { name: "Notification rules" });

    const save = screen.getByRole("button", { name: "Save rules" });
    expect(save).toHaveAttribute("aria-disabled", "true");
    expect(save).not.toBeDisabled();
    await user.click(save);

    expect(save).toHaveFocus();
    expect(store.puts).toHaveLength(0);
  });

  it("manyChannelsAndALongName_renderInsideTheScrollRegion_withRowHeaders", async () => {
    signedIn();
    const many: ChannelResponse[] = [
      { ...eng, name: "n".repeat(255) },
      ...Array.from({ length: 11 }, (_, index) => ({ ...release, id: `m${index}`, name: `channel ${index}` })),
    ];
    serveChannels(many);
    serveRules();
    renderRoute(ROUTE);

    const table = await screen.findByRole("table", { name: "Notification rules" });
    const region = within(screen.getByRole("region", { name: "Notification rules" }));
    expect(region.getByRole("table")).toBe(table);
    expect(screen.getByRole("region", { name: "Notification rules" })).toHaveClass("overflow-x-auto");
    expect(within(table).getByText("n".repeat(255))).toBeInTheDocument();
    const rowHeader = within(table).getByRole("rowheader", { name: "Run failed" });
    expect(rowHeader).toHaveAttribute("scope", "row");
  });
});
