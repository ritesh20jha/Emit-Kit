import { act, cleanup, render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { beforeEach, expect, test } from "vitest";
import { formatDate } from "@/lib/utils/dates";
import { defaultMe } from "@/test/msw/handlers/me";
import { projectHandlers } from "@/test/msw/handlers/projects";
import { defaultSource, multiSpecHandlers, repoSource, urlSource } from "@/test/msw/handlers/spec-sources";
import { server } from "@/test/msw/server";
import { renderRoute } from "@/test/renderRoute";
import { stubWidth } from "@/test/spec-source-dom";
import { SourceList } from "./SourceList";

const LIST = "/api/v1/projects/:id/spec-sources";

// A viewport at least 768px wide, so the table shows. stubWidth(false) shows the card list instead.
beforeEach(() => {
  stubWidth(true);
  server.use(...projectHandlers);
});

/** The labels of a card's entries, in order. The Actions label is sr-only, so it is read from the text content. */
function entryLabels(card: HTMLElement): string[] {
  return Array.from(card.querySelectorAll("dt"), (term) => term.textContent ?? "");
}

/** The value of one labelled field in a card. */
function field(card: HTMLElement, label: string): HTMLElement {
  return within(card).getByText(label, { selector: "dt" }).nextElementSibling as HTMLElement;
}

/** The settings page's Spec sources panel, the region the page's content lives in. */
async function sourcesPanel() {
  return screen.findByRole("region", { name: "Spec sources" });
}

test("settings sub-tabs show General and Spec sources when MULTI_SPEC is on", async () => {
  server.use(...multiSpecHandlers());
  renderRoute("/projects/p1/settings");

  const strip = await screen.findByRole("navigation", { name: "Project settings" });
  expect(within(strip).getByRole("link", { name: "General" })).toHaveAttribute("href", "/projects/p1/settings");
  expect(within(strip).getByRole("link", { name: "Spec sources" })).toHaveAttribute("href", "/projects/p1/settings/sources");
});

test("the sub-tabs keep the selected source in the URL", async () => {
  server.use(...multiSpecHandlers());
  renderRoute("/projects/p1/settings?source=billing");

  const strip = await screen.findByRole("navigation", { name: "Project settings" });
  const general = within(strip).getByRole("link", { name: "General" });
  const sources = within(strip).getByRole("link", { name: "Spec sources" });
  expect(general).toHaveAttribute("href", "/projects/p1/settings?source=billing");
  expect(sources).toHaveAttribute("href", "/projects/p1/settings/sources?source=billing");
  expect(general).toHaveAttribute("aria-current", "page");
  expect(sources).not.toHaveAttribute("aria-current");
});

test("with MULTI_SPEC off there is no tab strip and /settings/sources shows not-found without calling the API", async () => {
  let listCalls = 0;
  let meServed = false;
  server.use(
    http.get("/api/v1/me", () => {
      meServed = true;
      return HttpResponse.json({ ...defaultMe, features: [] });
    }),
    http.get(LIST, () => {
      listCalls += 1;
      return HttpResponse.json([defaultSource]);
    }),
  );
  renderRoute("/projects/p1/settings");
  // The strip must not show once the flags have answered, so wait for that answer before checking.
  expect(await screen.findByRole("heading", { name: "Webhook" })).toBeInTheDocument();
  await act(() => new Promise((resolve) => setTimeout(resolve, 0)));
  expect(meServed).toBe(true);
  expect(screen.queryByRole("navigation", { name: "Project settings" })).not.toBeInTheDocument();
  cleanup();

  renderRoute("/projects/p1/settings/sources");
  expect(await screen.findByRole("heading", { name: /not found/i })).toBeInTheDocument();
  expect(listCalls).toBe(0);
});

test("the project Settings tab stays current on /settings/sources", async () => {
  server.use(...multiSpecHandlers());
  renderRoute("/projects/p1/settings/sources");

  const sections = await screen.findByRole("navigation", { name: "Sections" });
  expect(within(sections).getByRole("link", { name: "Settings" })).toHaveAttribute("aria-current", "page");
  expect(within(sections).getByRole("link", { name: "Overview" })).not.toHaveAttribute("aria-current");
});

test("on a narrow screen each source is a card with the same fields", async () => {
  stubWidth(false);
  server.use(...multiSpecHandlers());
  renderRoute("/projects/p1/settings/sources");

  const list = await screen.findByRole("list", { name: "Spec sources list" });
  const billing = within(list).getByText("Billing").closest("li") as HTMLElement;
  expect(field(billing, "Name")).toHaveTextContent("Billing");
  expect(field(billing, "Slug")).toHaveTextContent("billing");
  expect(field(billing, "Kind")).toHaveTextContent("URL");
  expect(field(billing, "Path or URL")).toHaveTextContent("https://api.example.test/openapi.yaml");
  expect(field(billing, "Package suffix")).toHaveTextContent("billing");
  expect(field(billing, "Last fetch")).toHaveTextContent("Succeeded");
  expect(field(billing, "Last fetch")).toHaveTextContent(formatDate(urlSource.lastFetch?.at ?? ""));
  expect(within(list).getAllByRole("listitem")).toHaveLength(3);
});

test("list shows name, slug, kind, path or url, package suffix and last fetch status", async () => {
  server.use(...multiSpecHandlers());
  renderRoute("/projects/p1/settings/sources");

  const table = await screen.findByRole("region", { name: "Spec sources list" });
  const billing = within(table).getByText("Billing").closest("tr") as HTMLElement;
  const cells = within(billing).getAllByRole("cell");
  expect(cells[0]).toHaveTextContent("Billing");
  expect(cells[1]).toHaveTextContent("billing");
  expect(cells[2]).toHaveTextContent("URL");
  expect(cells[3]).toHaveTextContent("https://api.example.test/openapi.yaml");
  expect(cells[4]).toHaveTextContent("billing");
  expect(cells[5]).toHaveTextContent("Succeeded");
  expect(cells[5]).toHaveTextContent(formatDate(urlSource.lastFetch?.at ?? ""));

  // The default source has no package suffix, so its cell says None.
  const main = within(table).getByText("Main spec").closest("tr") as HTMLElement;
  const mainCells = within(main).getAllByRole("cell");
  expect(mainCells[1]).toHaveTextContent("default");
  expect(mainCells[2]).toHaveTextContent("Repository file");
  expect(mainCells[3]).toHaveTextContent("openapi/billing.yaml");
  expect(mainCells[4]).toHaveTextContent("None");

  const ledger = within(table).getByText("Ledger").closest("tr") as HTMLElement;
  const ledgerCells = within(ledger).getAllByRole("cell");
  expect(ledgerCells[2]).toHaveTextContent("Repository file");
  expect(ledgerCells[3]).toHaveTextContent(repoSource.specPath ?? "");
});

test("last fetch status is shown as never run when lastFetch is absent", async () => {
  server.use(...multiSpecHandlers());
  renderRoute("/projects/p1/settings/sources");

  const table = await screen.findByRole("region", { name: "Spec sources list" });
  const main = within(table).getByText("Main spec").closest("tr") as HTMLElement;
  expect(within(main).getByText("Never run")).toBeInTheDocument();
  expect(within(main).queryByTestId("status-icon")).not.toBeInTheDocument();
});

test("without CONFIG_EDIT the list is read-only: no add, edit or remove controls", async () => {
  server.use(...multiSpecHandlers("VIEWER"));
  renderRoute("/projects/p1/settings/sources");

  const panel = await sourcesPanel();
  expect(await within(panel).findByRole("region", { name: "Spec sources list" })).toBeInTheDocument();
  expect(within(panel).getByText("You have view access. Ask an org admin to change the spec sources.")).toBeInTheDocument();
  expect(within(panel).queryAllByRole("button")).toHaveLength(0);
});

test("an admin sees the list without the view-only note", async () => {
  server.use(...multiSpecHandlers("ADMIN"));
  renderRoute("/projects/p1/settings/sources");

  const panel = await sourcesPanel();
  expect(await within(panel).findByRole("region", { name: "Spec sources list" })).toBeInTheDocument();
  expect(within(panel).queryByText(/You have view access/)).not.toBeInTheDocument();
});

test("the list shows a loading skeleton while the sources load", async () => {
  let release!: () => void;
  const gate = new Promise<void>((resolve) => {
    release = resolve;
  });
  server.use(
    http.get(LIST, async () => {
      await gate;
      return HttpResponse.json([defaultSource]);
    }),
    ...multiSpecHandlers(),
  );
  renderRoute("/projects/p1/settings/sources");

  const panel = await sourcesPanel();
  expect(within(panel).getByText("Loading the spec sources…")).toBeInTheDocument();
  release();
  expect(await within(panel).findByRole("region", { name: "Spec sources list" })).toBeInTheDocument();
});

test("a failed load shows the error and Retry loads the list", async () => {
  const user = userEvent.setup();
  let calls = 0;
  server.use(
    http.get(LIST, () => {
      calls += 1;
      if (calls === 1) {
        return HttpResponse.json(
          { type: "about:blank", title: "Server error", status: 500, code: "INTERNAL", detail: "The spec sources could not be read." },
          { status: 500 },
        );
      }
      return HttpResponse.json([defaultSource]);
    }),
    ...multiSpecHandlers(),
  );
  renderRoute("/projects/p1/settings/sources");

  const panel = await sourcesPanel();
  expect(await within(panel).findByText("The spec sources could not be read.")).toBeInTheDocument();
  const retry = within(panel).getByRole("button", { name: "Retry" });
  await user.click(retry);
  expect(await within(panel).findByRole("region", { name: "Spec sources list" })).toBeInTheDocument();
  expect(calls).toBe(2);
});

test("an empty list shows the empty state", async () => {
  server.use(
    http.get(LIST, () => HttpResponse.json([])),
    ...multiSpecHandlers(),
  );
  renderRoute("/projects/p1/settings/sources");

  const panel = await sourcesPanel();
  expect(await within(panel).findByText("No spec sources yet")).toBeInTheDocument();
  expect(within(panel).queryByRole("region", { name: "Spec sources list" })).not.toBeInTheDocument();
});

test("a failed flag request shows the error, and Retry then shows the page", async () => {
  const user = userEvent.setup();
  let orgScopedCalls = 0;
  server.use(
    http.get("/api/v1/me", ({ request }) => {
      const orgId = new URL(request.url).searchParams.get("orgId");
      // Only the first org-scoped read fails. The unscoped /me that the _app guard reads keeps working.
      if (orgId !== null && orgScopedCalls++ === 0) {
        return HttpResponse.json({ type: "about:blank", title: "Server error", status: 500, code: "INTERNAL" }, { status: 500 });
      }
      return HttpResponse.json({ ...defaultMe, features: orgId === "org1" ? ["MULTI_SPEC"] : [] });
    }),
    ...multiSpecHandlers(),
  );
  renderRoute("/projects/p1/settings/sources");

  await user.click(await screen.findByRole("button", { name: "Retry" }));

  expect(await screen.findByRole("region", { name: "Spec sources list" })).toBeInTheDocument();
});

test("a 403 for the project shows the no-access state", async () => {
  server.use(
    ...multiSpecHandlers(),
    http.get("/api/v1/projects/:id", () =>
      HttpResponse.json({ type: "about:blank", title: "Forbidden", status: 403, code: "FORBIDDEN" }, { status: 403 }),
    ),
  );
  renderRoute("/projects/p1/settings/sources");

  expect(await screen.findByText("You need admin access to view this project. Ask an org admin.")).toBeInTheDocument();
});


test("an admin gets an Add source button and an Edit button named for each repository source", async () => {
  server.use(...multiSpecHandlers("ADMIN"));
  renderRoute("/projects/p1/settings/sources");

  expect(await screen.findByRole("button", { name: "Add source" })).toBeInTheDocument();
  for (const name of ["Main spec", "Ledger"]) {
    expect(await screen.findByRole("button", { name: `Edit ${name}` })).toBeInTheDocument();
  }
});

test("with SPEC_URL off a URL source has no Edit button, and the other sources keep theirs", async () => {
  server.use(...multiSpecHandlers("ADMIN"));
  renderRoute("/projects/p1/settings/sources");

  await screen.findByRole("button", { name: "Edit Ledger" });
  expect(screen.queryByRole("button", { name: "Edit Billing" })).not.toBeInTheDocument();
  expect(screen.getByRole("button", { name: "Edit Main spec" })).toBeInTheDocument();
});

test("on a narrow screen each card's Actions entry holds only the actions its row has", async () => {
  stubWidth(false);
  server.use(...multiSpecHandlers("ADMIN"));
  renderRoute("/projects/p1/settings/sources");

  const list = await screen.findByRole("list", { name: "Spec sources list" });
  // The Edit button appears once CONFIG_EDIT is known, so wait for it before reading the cards.
  await screen.findByRole("button", { name: "Edit Ledger" });
  // SPEC_URL is off, so the URL row has no Edit. Its Remove is still there.
  const billing = within(list).getByText("Billing").closest("li") as HTMLElement;
  expect(entryLabels(billing)).toContain("Actions");
  expect(within(billing).queryByRole("button", { name: "Edit Billing" })).not.toBeInTheDocument();
  expect(within(billing).getByRole("button", { name: "Remove Billing" })).toBeInTheDocument();
  // The default source has Edit and no Remove.
  const main = within(list).getByText("Main spec").closest("li") as HTMLElement;
  expect(within(main).getByRole("button", { name: "Edit Main spec" })).toBeInTheDocument();
  expect(within(main).queryByRole("button", { name: "Remove Main spec" })).not.toBeInTheDocument();
});

test("a row with no actions gets no Actions entry on a narrow screen", () => {
  stubWidth(false);
  render(<SourceList sources={[urlSource]} onEdit={() => {}} isEditable={() => false} />);
  const card = screen.getByText("Billing").closest("li") as HTMLElement;
  expect(entryLabels(card)).toContain("Name");
  expect(entryLabels(card)).not.toContain("Actions");
});

test("the default source has no Remove button, and every other source has one named for it", async () => {
  server.use(...multiSpecHandlers("ADMIN"));
  renderRoute("/projects/p1/settings/sources");

  await screen.findByRole("button", { name: "Edit Ledger" });
  expect(screen.queryByRole("button", { name: "Remove Main spec" })).not.toBeInTheDocument();
  // SPEC_URL is off, and the URL source still has Remove.
  for (const name of ["Billing", "Ledger"]) {
    expect(screen.getByRole("button", { name: `Remove ${name}` })).toBeInTheDocument();
  }
});

test("the table keeps the slug whole, lets a path break anywhere, and keeps Edit and Remove on one line", async () => {
  server.use(...multiSpecHandlers("ADMIN"));
  renderRoute("/projects/p1/settings/sources");

  const table = await screen.findByRole("region", { name: "Spec sources list" });
  await within(table).findByRole("button", { name: "Edit Ledger" });
  const main = within(table).getByText("Main spec").closest("tr") as HTMLElement;
  const cells = within(main).getAllByRole("cell");
  // A slug breaks only at a word boundary, so "default" never splits mid-word.
  expect(cells[1]?.firstElementChild).toHaveClass("break-words");
  expect(cells[1]?.firstElementChild).not.toHaveClass("break-all");
  // A path or URL may break anywhere, because it has no spaces to break at.
  const ledger = within(table).getByText("Ledger").closest("tr") as HTMLElement;
  expect(within(ledger).getAllByRole("cell")[3]?.firstElementChild).toHaveClass("break-all");
  expect(within(ledger).getByRole("button", { name: "Edit Ledger" }).parentElement).toHaveClass("whitespace-nowrap");
});
