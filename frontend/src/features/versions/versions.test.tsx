import { screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { beforeEach, expect, test } from "vitest";
import type { components } from "@/lib/api/generated/schema";
import { projectHandlers } from "@/test/msw/handlers/projects";
import { multiSpecHandlers } from "@/test/msw/handlers/spec-sources";
import { server } from "@/test/msw/server";
import { renderRoute, stubViewport } from "@/test/renderRoute";

type VersionResponse = components["schemas"]["VersionResponse"];

// jsdom lacks the pointer-capture and scroll APIs that Radix Select calls when it opens.
Element.prototype.hasPointerCapture = () => false;
Element.prototype.releasePointerCapture = () => {};
Element.prototype.scrollIntoView = () => {};

beforeEach(() => {
  stubViewport();
  server.use(...projectHandlers);
});

test("versions row expands changelog", async () => {
  const user = userEvent.setup();
  renderRoute("/projects/p1/versions");

  const row = await screen.findByRole("button", { name: "1.4.0" });
  expect(row).toHaveAttribute("aria-expanded", "false");
  expect(screen.queryByText("Added the invoice endpoints.")).not.toBeInTheDocument();

  await user.click(row);

  expect(row).toHaveAttribute("aria-expanded", "true");
  expect(screen.getByText("Added the invoice endpoints.")).toBeInTheDocument();
  // The changelog is plain text: markup in it is shown as written, and no image element is created.
  expect(screen.getByText('<img src=x onerror="alert(1)">')).toBeInTheDocument();
  expect(document.querySelector('img[src="x"]')).toBeNull();
});

/** Each source publishes its own 1.0.0, so the same version number appears once per source. */
const firstRelease = (changelog: string): VersionResponse => ({
  id: "v-1-0-0",
  version: "1.0.0",
  changeType: "MAJOR",
  changelog,
  createdAt: "2026-11-10T09:00:00Z",
  runId: "r1",
  specSourceId: null,
  publishes: [],
});

/** Opens the source switcher and picks the source with this label. */
async function pickSource(user: ReturnType<typeof userEvent.setup>, label: string) {
  await user.click(screen.getByRole("combobox", { name: "Spec source" }));
  await user.click(await screen.findByRole("option", { name: label }));
}

test("versions list shows only the selected source, and each switch collapses the open row", async () => {
  const user = userEvent.setup();
  const sent: (string | null)[] = [];
  server.use(
    ...multiSpecHandlers(),
    http.get("/api/v1/projects/:id/versions", ({ request }) => {
      const source = new URL(request.url).searchParams.get("specSource");
      sent.push(source);
      return HttpResponse.json(source === "src-ledger" ? [firstRelease("Ledger launch.")] : [firstRelease("Main launch.")]);
    }),
  );
  const router = renderRoute("/projects/p1/versions?source=ledger");

  // Ledger's row is open. Main is opened for the first time, so it is not cached yet.
  await user.click(await screen.findByRole("button", { name: "1.0.0" }));
  expect(screen.getByText("Ledger launch.")).toBeInTheDocument();
  expect(sent).toEqual(["src-ledger"]);
  await pickSource(user, "Main spec");
  await waitFor(() => expect(router.state.location.search).toEqual({}));
  expect(router.state.location.pathname).toBe("/projects/p1/versions");
  await waitFor(() => expect(sent.at(-1)).toBeNull());
  expect(await screen.findByRole("button", { name: "1.0.0" })).toHaveAttribute("aria-expanded", "false");
  expect(screen.queryByText("Ledger launch.")).not.toBeInTheDocument();

  // Main's row is open now. Back to Ledger, which is cached: its row must come back collapsed.
  await user.click(screen.getByRole("button", { name: "1.0.0" }));
  expect(screen.getByText("Main launch.")).toBeInTheDocument();
  await pickSource(user, "Ledger");
  await waitFor(() => expect(router.state.location.search).toEqual({ source: "ledger" }));
  await waitFor(() => expect(sent.at(-1)).toBe("src-ledger"));
  expect(screen.getByRole("button", { name: "1.0.0" })).toHaveAttribute("aria-expanded", "false");
  expect(screen.queryByText("Main launch.")).not.toBeInTheDocument();

  // Ledger's row is open again. Switching to the cached Main must collapse it.
  await user.click(screen.getByRole("button", { name: "1.0.0" }));
  expect(screen.getByText("Ledger launch.")).toBeInTheDocument();
  await pickSource(user, "Main spec");
  await waitFor(() => expect(router.state.location.search).toEqual({}));
  await waitFor(() => expect(sent.at(-1)).toBeNull());
  expect(screen.getByRole("button", { name: "1.0.0" })).toHaveAttribute("aria-expanded", "false");
  expect(screen.queryByText("Ledger launch.")).not.toBeInTheDocument();
});
