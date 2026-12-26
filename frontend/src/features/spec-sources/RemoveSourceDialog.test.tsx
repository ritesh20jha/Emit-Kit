import { act, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { onlineManager } from "@tanstack/react-query";
import { http, HttpResponse } from "msw";
import { afterEach, beforeEach, expect, test, vi } from "vitest";
import type { components } from "@/lib/api/generated/schema";
import { projectHandlers } from "@/test/msw/handlers/projects";
import { defaultSource, multiSpecHandlers, repoSource, urlSource } from "@/test/msw/handlers/spec-sources";
import { server } from "@/test/msw/server";
import { renderRoute } from "@/test/renderRoute";
import { stubWidth } from "@/test/spec-source-dom";
import { toast } from "@/ui";

type SpecSource = components["schemas"]["SpecSourceView"];
type Counts = components["schemas"]["SpecSourceUsage"];

const LIST = "/api/v1/projects/:id/spec-sources";
const PAGE = "/projects/p1/settings/sources";
const ALL_SOURCES = [defaultSource, urlSource, repoSource];
const WITHOUT_LEDGER = [defaultSource, urlSource];

let consoleSpies: ReturnType<typeof vi.spyOn>[] = [];

beforeEach(() => {
  stubWidth(true);
  server.use(...projectHandlers);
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

interface SetupOptions {
  sources?: SpecSource[];
  counts?: Counts;
  /** Answers each usage request, by call number from 1. Defaults to the counts. */
  usage?: (call: number) => Response | Promise<Response>;
  /** Answers each DELETE. Defaults to 204, which also removes the source from the list. */
  deleteAnswer?: () => Response;
}

/**
 * A small server for the remove flow. Each usage request and each DELETE is recorded. A DELETE that succeeds drops
 * the source from the list. setList changes what the server holds between steps.
 */
function setup({ sources = ALL_SOURCES, counts = { runs: 3, versions: 1 }, usage, deleteAnswer }: SetupOptions = {}) {
  const usageCalls: string[] = [];
  const deletes: URL[] = [];
  let list = [...sources];
  server.use(
    http.get(LIST, () => HttpResponse.json(list)),
    http.get("/api/v1/spec-sources/:sid/usage", ({ params }) => {
      usageCalls.push(String(params.sid));
      return usage ? usage(usageCalls.length) : HttpResponse.json(counts);
    }),
    http.delete("/api/v1/spec-sources/:sid", ({ request, params }) => {
      deletes.push(new URL(request.url));
      if (deleteAnswer) return deleteAnswer();
      list = list.filter((source) => source.id !== params.sid);
      return new HttpResponse(null, { status: 204 });
    }),
    ...multiSpecHandlers("ADMIN"),
  );
  return {
    usageCalls,
    deletes,
    setList: (next: SpecSource[]) => {
      list = next;
    },
  };
}

/** A problem body with the status it is sent with. */
function problem(status: number, body: Record<string, unknown>) {
  return () => HttpResponse.json({ type: "about:blank", title: "Error", status, ...body }, { status });
}

/** Opens the page and waits for its list. */
async function openPage(path = PAGE) {
  const router = renderRoute(path);
  await screen.findByRole("region", { name: "Spec sources list" });
  return router;
}

/** Clicks a row's Remove and returns the dialog. */
async function openRemove(user: ReturnType<typeof userEvent.setup>, name: string) {
  await user.click(await screen.findByRole("button", { name: `Remove ${name}` }));
  return screen.findByRole("dialog", { name: `Remove ${name}?` });
}

function confirmButton(dialog: HTMLElement) {
  return within(dialog).getByRole("button", { name: "Remove source" });
}

test("the usage request waits until the dialog opens", async () => {
  const user = userEvent.setup();
  const { usageCalls } = setup();
  await openPage();
  expect(usageCalls).toEqual([]);

  await openRemove(user, "Ledger");
  await waitFor(() => expect(usageCalls).toEqual(["src-ledger"]));
});

test("the dialog names the source and shows its run and version counts", async () => {
  const user = userEvent.setup();
  setup({ counts: { runs: 3, versions: 1 } });
  await openPage();

  const dialog = await openRemove(user, "Ledger");
  expect(await within(dialog).findByText("3 runs")).toBeInTheDocument();
  expect(within(dialog).getByText("1 version")).toBeInTheDocument();
  expect(dialog).toHaveAccessibleDescription(expect.stringContaining("Its runs and versions are removed too. This cannot be undone."));
});

test.each([
  { counts: { runs: 0, versions: 0 }, shown: ["No runs", "No versions"] },
  { counts: { runs: 1, versions: 2 }, shown: ["1 run", "2 versions"] },
])("counts read $shown rather than a bare number", async ({ counts, shown }) => {
  const user = userEvent.setup();
  setup({ counts });
  await openPage();

  const dialog = await openRemove(user, "Ledger");
  for (const text of shown) {
    expect(await within(dialog).findByText(text)).toBeInTheDocument();
  }
  expect(within(dialog).queryByText(/^0 runs$|^0 versions$/)).not.toBeInTheDocument();
});

test("confirm is disabled while the counts load", async () => {
  const user = userEvent.setup();
  let release!: () => void;
  const gate = new Promise<void>((resolve) => {
    release = resolve;
  });
  setup({
    usage: async () => {
      await gate;
      return HttpResponse.json({ runs: 2, versions: 0 });
    },
  });
  await openPage();

  const dialog = await openRemove(user, "Ledger");
  expect(confirmButton(dialog)).toBeDisabled();
  expect(dialog).toHaveAccessibleDescription(expect.stringContaining("Counting the runs and versions"));

  release();
  expect(await within(dialog).findByText("2 runs")).toBeInTheDocument();
  expect(confirmButton(dialog)).toBeEnabled();
});

test("a failed count shows Retry and keeps confirm disabled, and Retry recovers", async () => {
  const user = userEvent.setup();
  const { usageCalls } = setup({
    usage: (call) =>
      call === 1
        ? HttpResponse.json({ type: "about:blank", title: "Server error", status: 500, code: "INTERNAL" }, { status: 500 })
        : HttpResponse.json({ runs: 2, versions: 1 }),
  });
  await openPage();

  const dialog = await openRemove(user, "Ledger");
  const retry = await within(dialog).findByRole("button", { name: "Retry" });
  expect(dialog).toHaveAccessibleDescription(expect.stringContaining("could not be counted"));
  expect(confirmButton(dialog)).toBeDisabled();

  await user.click(retry);
  expect(await within(dialog).findByText("2 runs")).toBeInTheDocument();
  expect(confirmButton(dialog)).toBeEnabled();
  expect(usageCalls).toHaveLength(2);
});

test("a failed background refresh keeps the counts already read and leaves confirm enabled", async () => {
  const user = userEvent.setup();
  const { usageCalls } = setup({
    usage: (call) => (call === 1 ? HttpResponse.json({ runs: 3, versions: 1 }) : problem(500, { code: "INTERNAL" })()),
  });
  await openPage();

  const dialog = await openRemove(user, "Ledger");
  await within(dialog).findByText("3 runs");
  // Going offline and back online refetches the stale count, which now fails. The counts stay on screen.
  act(() => {
    onlineManager.setOnline(false);
    onlineManager.setOnline(true);
  });
  await waitFor(() => expect(usageCalls).toHaveLength(2));
  await act(() => new Promise((resolve) => setTimeout(resolve, 20)));

  expect(within(dialog).getByText("3 runs")).toBeInTheDocument();
  expect(confirmButton(dialog)).toBeEnabled();
});

test("a usage 404 says the source was not found and leaves confirm enabled", async () => {
  const user = userEvent.setup();
  setup({ usage: problem(404, { code: "NOT_FOUND" }) });
  await openPage();

  const dialog = await openRemove(user, "Ledger");
  expect(await within(dialog).findByText(/This source was not found/)).toBeInTheDocument();
  expect(confirmButton(dialog)).toBeEnabled();
});

test("confirming sends DELETE with confirm=true, refreshes the list and closes", async () => {
  const user = userEvent.setup();
  const { deletes } = setup();
  await openPage();

  const dialog = await openRemove(user, "Ledger");
  await within(dialog).findByText("3 runs");
  await user.click(confirmButton(dialog));

  await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
  expect(deletes).toHaveLength(1);
  expect(deletes[0]?.pathname).toBe("/api/v1/spec-sources/src-ledger");
  expect(deletes[0]?.searchParams.get("confirm")).toBe("true");
  const list = screen.getByRole("region", { name: "Spec sources list" });
  expect(within(list).queryByRole("row", { name: /Ledger/ })).not.toBeInTheDocument();
  expect(await screen.findByText("Spec source removed")).toBeInTheDocument();
  expect(screen.queryByText("This spec source is no longer available")).not.toBeInTheDocument();
});

test("a 409 from DELETE shows the server message, keeps the dialog open and the source listed", async () => {
  const user = userEvent.setup();
  setup({ deleteAnswer: problem(409, { code: "CONFLICT", detail: "A run is still in progress for this source." }) });
  await openPage();

  const dialog = await openRemove(user, "Ledger");
  await within(dialog).findByText("3 runs");
  await user.click(confirmButton(dialog));

  const alert = await within(dialog).findByRole("alert");
  expect(alert).toHaveTextContent("A run is still in progress for this source.");
  expect(screen.getByRole("dialog", { name: "Remove Ledger?" })).toBeInTheDocument();
  // The page behind an open dialog is hidden from assistive technology, so the list is queried with hidden.
  const list = screen.getByRole("region", { name: "Spec sources list", hidden: true });
  expect(within(list).getByRole("row", { name: /Ledger/, hidden: true })).toBeInTheDocument();
});

test("a 404 from DELETE means it is already removed: the dialog closes and the list refreshes", async () => {
  const user = userEvent.setup();
  const { setList } = setup({ deleteAnswer: () => new HttpResponse(null, { status: 404 }) });
  await openPage();

  const dialog = await openRemove(user, "Ledger");
  await within(dialog).findByText("3 runs");
  // The server no longer has the source, so the refreshed list leaves it out.
  setList(WITHOUT_LEDGER);
  await user.click(confirmButton(dialog));

  await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
  const list = screen.getByRole("region", { name: "Spec sources list" });
  await waitFor(() => expect(within(list).queryByRole("row", { name: /Ledger/ })).not.toBeInTheDocument());
  // The source was not removed by this request, so the success note does not show.
  expect(await screen.findByText("This spec source is no longer available")).toBeInTheDocument();
  expect(screen.queryByText("Spec source removed")).not.toBeInTheDocument();
});

test("reopening the dialog reads the counts again, and the earlier ones never show while it reads", async () => {
  const user = userEvent.setup();
  // The second read is held until released, so the window in which a stale count could show is visible.
  let release!: () => void;
  const gate = new Promise<void>((resolve) => {
    release = resolve;
  });
  const { usageCalls } = setup({
    usage: async (call) => {
      if (call === 1) return HttpResponse.json({ runs: 3, versions: 1 });
      await gate;
      return HttpResponse.json({ runs: 5, versions: 0 });
    },
  });
  await openPage();

  let dialog = await openRemove(user, "Ledger");
  await within(dialog).findByText("3 runs");
  await user.click(within(dialog).getByRole("button", { name: "Cancel" }));
  await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());

  dialog = await openRemove(user, "Ledger");
  expect(await within(dialog).findByText("Counting the runs and versions…")).toBeInTheDocument();
  expect(within(dialog).queryByText("3 runs")).not.toBeInTheDocument();
  expect(confirmButton(dialog)).toBeDisabled();

  release();
  expect(await within(dialog).findByText("5 runs")).toBeInTheDocument();
  expect(within(dialog).queryByText("3 runs")).not.toBeInTheDocument();
  expect(usageCalls).toEqual(["src-ledger", "src-ledger"]);
});

test("the counts sit in a polite live region that is there while they load", async () => {
  const user = userEvent.setup();
  let release!: () => void;
  const gate = new Promise<void>((resolve) => {
    release = resolve;
  });
  setup({
    usage: async () => {
      await gate;
      return HttpResponse.json({ runs: 3, versions: 1 });
    },
  });
  await openPage();

  const dialog = await openRemove(user, "Ledger");
  const live = dialog.querySelector('[aria-live="polite"]');
  expect(live).toHaveTextContent("Counting the runs and versions…");

  release();
  await within(dialog).findByText("3 runs");
  // The same region carries the counts, so a screen reader hears them arrive.
  expect(dialog.querySelector('[aria-live="polite"]')).toBe(live);
  expect(live).toHaveTextContent("3 runs");
});

test("Retry stays mounted and focused while the count is read again, and focus stays in the dialog after", async () => {
  const user = userEvent.setup();
  let release!: () => void;
  const gate = new Promise<void>((resolve) => {
    release = resolve;
  });
  setup({
    usage: async (call) => {
      if (call === 1) {
        return HttpResponse.json({ type: "about:blank", title: "Server error", status: 500, code: "INTERNAL" }, { status: 500 });
      }
      await gate;
      return HttpResponse.json({ runs: 2, versions: 1 });
    },
  });
  await openPage();

  const dialog = await openRemove(user, "Ledger");
  const retry = await within(dialog).findByRole("button", { name: "Retry" });
  await user.click(retry);

  await waitFor(() => expect(retry).toHaveAttribute("aria-busy", "true"));
  expect(retry).toBeInTheDocument();
  expect(retry).toHaveFocus();
  expect(confirmButton(dialog)).toBeDisabled();

  release();
  expect(await within(dialog).findByText("2 runs")).toBeInTheDocument();
  expect(confirmButton(dialog)).toBeEnabled();
  expect(dialog.contains(document.activeElement)).toBe(true);
});

test("focus stays where the user moved it while Retry's counts load", async () => {
  const user = userEvent.setup();
  let release!: () => void;
  const gate = new Promise<void>((resolve) => {
    release = resolve;
  });
  setup({
    usage: async (call) => {
      if (call === 1) {
        return HttpResponse.json({ type: "about:blank", title: "Server error", status: 500, code: "INTERNAL" }, { status: 500 });
      }
      await gate;
      return HttpResponse.json({ runs: 2, versions: 1 });
    },
  });
  await openPage();

  const dialog = await openRemove(user, "Ledger");
  await user.click(await within(dialog).findByRole("button", { name: "Retry" }));
  const cancel = within(dialog).getByRole("button", { name: "Cancel" });
  act(() => cancel.focus());
  expect(cancel).toHaveFocus();

  release();
  expect(await within(dialog).findByText("2 runs")).toBeInTheDocument();
  expect(cancel).toHaveFocus();
});

test("a removed source's counts are not requested again", async () => {
  const user = userEvent.setup();
  const { usageCalls } = setup();
  await openPage();

  const dialog = await openRemove(user, "Ledger");
  await within(dialog).findByText("3 runs");
  await user.click(confirmButton(dialog));
  await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
  await screen.findByText("Spec source removed");
  expect(usageCalls).toEqual(["src-ledger"]);
});

test("focus returns to the source's Remove button after cancel", async () => {
  const user = userEvent.setup();
  setup();
  await openPage();

  const dialog = await openRemove(user, "Ledger");
  await user.click(within(dialog).getByRole("button", { name: "Cancel" }));
  await waitFor(() => expect(screen.getByRole("button", { name: "Remove Ledger" })).toHaveFocus());
});

test("focus goes to Add source once the removed source's row is gone", async () => {
  const user = userEvent.setup();
  setup();
  await openPage();

  const dialog = await openRemove(user, "Ledger");
  await within(dialog).findByText("3 runs");
  await user.click(confirmButton(dialog));
  await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
  expect(screen.getByRole("button", { name: "Add source" })).toHaveFocus();
});

test("removing the selected source moves the URL to the default source, and the page keeps working", async () => {
  const user = userEvent.setup();
  setup();
  const router = await openPage(`${PAGE}?source=ledger`);

  const dialog = await openRemove(user, "Ledger");
  await within(dialog).findByText("3 runs");
  await user.click(confirmButton(dialog));

  await waitFor(() => expect(router.state.location.search).not.toHaveProperty("source"));
  expect(router.state.location.pathname).toBe(PAGE);
  await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
  const list = screen.getByRole("region", { name: "Spec sources list" });
  expect(within(list).getByRole("row", { name: /Billing/ })).toBeInTheDocument();

  await user.click(screen.getByRole("button", { name: "Add source" }));
  expect(await screen.findByRole("dialog", { name: "Add spec source" })).toBeInTheDocument();
});
