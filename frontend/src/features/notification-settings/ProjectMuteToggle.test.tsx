import { screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import type { components } from "@/lib/api/generated/schema";
import { qk } from "@/lib/api/queryKeys";
import { projectHandlers, project } from "@/test/msw/handlers/projects";
import { defaultMe } from "@/test/msw/handlers/me";
import { server } from "@/test/msw/server";
import { renderRoute, stubViewport } from "@/test/renderRoute";
import { toast } from "@/ui";

type MeResponse = components["schemas"]["MeResponse"];
type Role = components["schemas"]["Role"];

const ME_PATH = "/api/v1/me";
const PROJECT_PATH = "/api/v1/projects/:id";
const MUTE_PATH = "/api/v1/me/notification-mutes/:projectId";
const SWITCH_NAME = "Mute email for this project";
const SAVE_FAILED = { type: "about:blank", title: "Storage", status: 500, code: "STORAGE_ERROR", detail: "The mute could not be saved." };

Element.prototype.hasPointerCapture = () => false;
Element.prototype.releasePointerCapture = () => {};
Element.prototype.scrollIntoView = () => {};

function signedIn(role: Role = "ADMIN") {
  const me: MeResponse = {
    ...defaultMe,
    orgs: [{ orgId: "org1", name: "Acme", slug: "acme", isPersonal: false, role }],
    features: ["NOTIFICATIONS"],
  };
  server.use(http.get(ME_PATH, () => HttpResponse.json(me)));
}

/** A project whose emailMuted follows the mute endpoints, and a log of each mute request. */
function serveMute(muted: boolean) {
  const store = { muted, mutes: [] as string[] };
  server.use(
    http.get(PROJECT_PATH, () => HttpResponse.json({ ...project, emailMuted: store.muted })),
    http.put(MUTE_PATH, () => {
      store.mutes.push("PUT");
      store.muted = true;
      return new HttpResponse(null, { status: 204 });
    }),
    http.delete(MUTE_PATH, () => {
      store.mutes.push("DELETE");
      store.muted = false;
      return new HttpResponse(null, { status: 204 });
    }),
  );
  return store;
}

async function theSwitch() {
  return screen.findByRole("switch", { name: SWITCH_NAME });
}

beforeEach(() => {
  stubViewport();
  server.use(...projectHandlers);
});

afterEach(() => {
  server.events.removeAllListeners();
  toast.dismiss();
});

describe("project email mute", () => {
  it("mute_putsMuteEndpoint_switchOn", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serveMute(false);
    renderRoute("/projects/p1");

    const toggle = await theSwitch();
    expect(toggle).not.toBeChecked();
    await user.click(toggle);

    await waitFor(() => expect(toggle).toBeChecked());
    await waitFor(() => expect(store.mutes).toEqual(["PUT"]));
  });

  it("unmute_deletesMuteEndpoint_switchOff", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serveMute(true);
    renderRoute("/projects/p1");

    const toggle = await theSwitch();
    expect(toggle).toBeChecked();
    await user.click(toggle);

    await waitFor(() => expect(toggle).not.toBeChecked());
    await waitFor(() => expect(store.mutes).toEqual(["DELETE"]));
  });

  it("muteFails_rollsBackSwitch_andToasts", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serveMute(false);
    server.use(http.put(MUTE_PATH, () => HttpResponse.json(SAVE_FAILED, { status: 500 })));
    // The read that follows the failure is held, so only the rollback can put the switch back.
    let reads = 0;
    let release!: () => void;
    const gate = new Promise<void>((resolve) => {
      release = resolve;
    });
    server.use(
      http.get(PROJECT_PATH, async () => {
        reads += 1;
        if (reads >= 2) await gate;
        return HttpResponse.json({ ...project, emailMuted: store.muted });
      }),
    );
    renderRoute("/projects/p1");

    const toggle = await theSwitch();
    await waitFor(() => expect(reads).toBe(1));
    await user.click(toggle);

    expect(await screen.findByText(SAVE_FAILED.detail)).toBeInTheDocument();
    await waitFor(() => expect(reads).toBe(2));
    expect(toggle).not.toBeChecked();
    release();
    await waitFor(() => expect(toggle).not.toBeChecked());
  });

  it("switch_describesWhatTheMuteCovers", async () => {
    signedIn();
    serveMute(false);
    renderRoute("/projects/p1");

    expect(await theSwitch()).toHaveAccessibleDescription(
      "Stops this project's alerts to your public GitHub email address. Any other address of yours in a channel still gets them.",
    );
  });

  it("overview_flagOff_noToggle", async () => {
    // defaultMe carries no flags, so the org's NOTIFICATIONS flag is off.
    renderRoute("/projects/p1");

    expect(await screen.findByRole("region", { name: "Last run" })).toBeInTheDocument();
    expect(screen.queryByRole("switch", { name: SWITCH_NAME })).not.toBeInTheDocument();
  });

  it("viewer_canMute", async () => {
    const user = userEvent.setup();
    signedIn("VIEWER");
    const store = serveMute(false);
    renderRoute("/projects/p1");

    const toggle = await theSwitch();
    await user.click(toggle);

    await waitFor(() => expect(store.mutes).toEqual(["PUT"]));
  });

  it("optimistic_changesOnlyEmailMutedInTheCache", async () => {
    const user = userEvent.setup();
    signedIn();
    serveMute(false);
    let release!: () => void;
    const gate = new Promise<void>((resolve) => {
      release = resolve;
    });
    server.use(
      http.put(MUTE_PATH, async () => {
        await gate;
        return new HttpResponse(null, { status: 204 });
      }),
    );
    const router = renderRoute("/projects/p1");
    const queryClient = router.options.context.queryClient;
    const toggle = await theSwitch();

    await user.click(toggle);

    expect(toggle).toBeChecked();
    expect(queryClient.getQueryData(qk.projects.one("p1"))).toEqual({ ...project, emailMuted: true });
    release();
    await waitFor(() => expect(toggle).toBeChecked());
  });

  it("inFlightToggle_isIgnored_andKeepsFocus", async () => {
    const user = userEvent.setup();
    signedIn();
    serveMute(false);
    let puts = 0;
    let release!: () => void;
    const gate = new Promise<void>((resolve) => {
      release = resolve;
    });
    server.use(
      http.put(MUTE_PATH, async () => {
        puts += 1;
        await gate;
        return new HttpResponse(null, { status: 204 });
      }),
    );
    renderRoute("/projects/p1");
    const toggle = await theSwitch();

    await user.click(toggle);
    await waitFor(() => expect(puts).toBe(1));
    toggle.focus();
    await user.keyboard(" ");
    await user.click(toggle);

    expect(puts).toBe(1);
    expect(toggle).toHaveFocus();
    release();
    await waitFor(() => expect(toggle).not.toHaveAttribute("aria-disabled"));
    expect(puts).toBe(1);
  });

  it("staleRead_doesNotOverwriteTheOptimisticValue", async () => {
    const user = userEvent.setup();
    signedIn();
    const store = serveMute(false);
    let releaseRead!: () => void;
    const readGate = new Promise<void>((resolve) => {
      releaseRead = resolve;
    });
    let releasePut!: () => void;
    const putGate = new Promise<void>((resolve) => {
      releasePut = resolve;
    });
    let reads = 0;
    let staleAnswered = false;
    server.use(
      http.get(PROJECT_PATH, async () => {
        reads += 1;
        // The second read is the one in flight when the user toggles. It answers with the old value, late.
        if (reads === 2) {
          await readGate;
          staleAnswered = true;
          return HttpResponse.json({ ...project, emailMuted: false });
        }
        return HttpResponse.json({ ...project, emailMuted: store.muted });
      }),
      // The mute stays pending, so the optimistic value is still the one on screen when the stale read lands.
      http.put(MUTE_PATH, async () => {
        store.mutes.push("PUT");
        await putGate;
        store.muted = true;
        return new HttpResponse(null, { status: 204 });
      }),
    );
    const router = renderRoute("/projects/p1");
    const queryClient = router.options.context.queryClient;
    const toggle = await theSwitch();
    await waitFor(() => expect(reads).toBe(1));

    void queryClient.invalidateQueries({ queryKey: qk.projects.one("p1") });
    await waitFor(() => expect(reads).toBe(2));
    await user.click(toggle);
    expect(toggle).toBeChecked();

    releaseRead();
    await waitFor(() => expect(staleAnswered).toBe(true));
    await new Promise((resolve) => setTimeout(resolve, 50));
    expect(toggle).toBeChecked();

    releasePut();
    await waitFor(() => expect(store.mutes).toEqual(["PUT"]));
    await waitFor(() => expect(toggle).toBeChecked());
  });
});
