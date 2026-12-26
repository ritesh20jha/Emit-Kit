import { screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { afterEach, beforeEach, expect, test, vi } from "vitest";
import type { components } from "@/lib/api/generated/schema";
import { defaultMe } from "@/test/msw/handlers/me";
import { projectHandlers } from "@/test/msw/handlers/projects";
import { defaultSource, repoSource, urlSource } from "@/test/msw/handlers/spec-sources";
import { server } from "@/test/msw/server";
import { renderRoute } from "@/test/renderRoute";
import { stubRadixSelectApis, stubWidth } from "@/test/spec-source-dom";
import { toast } from "@/ui";

type SpecSource = components["schemas"]["SpecSourceView"];
type Role = components["schemas"]["Role"];
type Flag = components["schemas"]["FeatureFlag"];

const LIST = "/api/v1/projects/:id/spec-sources";
const PAGE = "/projects/p1/settings/sources";
const DEFAULT_LIST = [defaultSource, urlSource, repoSource];

stubRadixSelectApis();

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
  flags?: Flag[];
  role?: Role;
  sources?: SpecSource[];
  /** Replaces the default POST answer, e.g. with a problem body. */
  postAnswer?: () => Response;
  /** Replaces the default PATCH answer. */
  patchAnswer?: () => Response;
  /** Holds a POST until the returned release function is called. */
  holdPost?: boolean;
}

/**
 * A small server for the settings page: the list changes with each save, and every request body is recorded
 * in posts and patches. A POST answers 201 and a PATCH 200 with the saved source, unless a test overrides it.
 */
function setup({
  flags = ["MULTI_SPEC"],
  role = "ADMIN",
  sources = DEFAULT_LIST,
  postAnswer,
  patchAnswer,
  holdPost = false,
}: SetupOptions = {}) {
  const posts: unknown[] = [];
  const patches: { sid: string; body: unknown }[] = [];
  let list = [...sources];
  let release: () => void = () => {};
  const gate = new Promise<void>((resolve) => {
    release = resolve;
  });
  server.use(
    http.get("/api/v1/me", ({ request }) => {
      const orgId = new URL(request.url).searchParams.get("orgId");
      const orgs = defaultMe.orgs.map((org) => ({ ...org, role }));
      return HttpResponse.json({ ...defaultMe, orgs, features: orgId === "org1" ? flags : [] });
    }),
    http.get(LIST, () => HttpResponse.json(list)),
    http.post(LIST, async ({ request }) => {
      const body = (await request.json()) as Record<string, unknown>;
      posts.push(body);
      if (holdPost) await gate;
      if (postAnswer) return postAnswer();
      const created: SpecSource = {
        id: `src-${posts.length}`,
        name: String(body.name),
        slug: String(body.slug),
        kind: body.kind as SpecSource["kind"],
        isDefault: false,
        lastFetch: null,
        url: (body.url as string | undefined) ?? null,
        specPath: (body.specPath as string | undefined) ?? null,
        packageSuffix: (body.packageSuffix as string | undefined) ?? null,
        urlAuthHeaderSet: typeof body.urlAuthHeader === "string",
        projectId: "p1",
        createdAt: "2026-11-04T10:00:00Z",
      };
      list = [...list, created];
      return HttpResponse.json(created, { status: 201 });
    }),
    http.patch("/api/v1/spec-sources/:sid", async ({ request, params }) => {
      const body = (await request.json()) as Record<string, unknown>;
      patches.push({ sid: String(params.sid), body });
      if (patchAnswer) return patchAnswer();
      const current = list.find((source) => source.id === params.sid);
      const saved: SpecSource = {
        ...(current ?? defaultSource),
        name: String(body.name),
        packageSuffix: (body.packageSuffix as string) || null,
        urlAuthHeaderSet: typeof body.urlAuthHeader === "string" || Boolean(current?.urlAuthHeaderSet),
      };
      list = list.map((source) => (source.id === params.sid ? saved : source));
      return HttpResponse.json(saved);
    }),
  );
  return { posts, patches, release: () => release() };
}

/** A problem body with the status it is sent with. */
function problem(status: number, body: Record<string, unknown>) {
  return () => HttpResponse.json({ type: "about:blank", title: "Error", status, ...body }, { status });
}

/** Opens the page and waits for its list. */
async function openPage() {
  renderRoute(PAGE);
  await screen.findByRole("region", { name: "Spec sources list" });
}

async function openAdd(user: ReturnType<typeof userEvent.setup>) {
  await user.click(await screen.findByRole("button", { name: "Add source" }));
  return screen.findByRole("dialog", { name: "Add spec source" });
}

async function openEdit(user: ReturnType<typeof userEvent.setup>, name: string) {
  // A URL source's Edit appears once the SPEC_URL flag has loaded, which can take longer than the default wait.
  await user.click(await screen.findByRole("button", { name: `Edit ${name}` }, { timeout: 4000 }));
  return screen.findByRole("dialog", { name: "Edit spec source" });
}

async function pickKind(user: ReturnType<typeof userEvent.setup>, dialog: HTMLElement, label: string) {
  await user.click(within(dialog).getByRole("combobox", { name: "Kind" }));
  await user.click(await screen.findByRole("option", { name: label }));
}

async function fillRepo(
  user: ReturnType<typeof userEvent.setup>,
  dialog: HTMLElement,
  values: { name: string; slug: string; specPath: string },
) {
  await user.type(within(dialog).getByLabelText("Name"), values.name);
  await user.type(within(dialog).getByLabelText("Slug"), values.slug);
  await user.type(within(dialog).getByLabelText("Spec file path"), values.specPath);
}

async function submit(user: ReturnType<typeof userEvent.setup>, dialog: HTMLElement, label: string) {
  await user.click(within(dialog).getByRole("button", { name: label }));
}

const LEDGER_BODY = { name: "Ledger v2", slug: "ledger-v2", specPath: "openapi/ledger-v2.yaml" };

test("REPO_FILE kind shows the path field and hides the URL fields", async () => {
  const user = userEvent.setup();
  setup({ flags: ["MULTI_SPEC", "SPEC_URL"] });
  await openPage();

  const dialog = await openAdd(user);
  expect(within(dialog).getByLabelText("Spec file path")).toBeInTheDocument();
  expect(within(dialog).queryByLabelText("Spec URL")).not.toBeInTheDocument();
  expect(within(dialog).queryByLabelText("Auth header")).not.toBeInTheDocument();
});

test("URL kind shows url and the auth header SecretField", async () => {
  const user = userEvent.setup();
  setup({ flags: ["MULTI_SPEC", "SPEC_URL"] });
  await openPage();

  const dialog = await openAdd(user);
  await pickKind(user, dialog, "URL");
  expect(within(dialog).getByLabelText("Spec URL")).toBeInTheDocument();
  expect(within(dialog).getByLabelText("Auth header")).toHaveAttribute("type", "password");
  expect(within(dialog).queryByLabelText("Spec file path")).not.toBeInTheDocument();
});

test("slug rule rejects Upper_Case and a 41-character slug", async () => {
  const user = userEvent.setup();
  const { posts } = setup();
  await openPage();

  const dialog = await openAdd(user);
  await user.type(within(dialog).getByLabelText("Name"), "Ledger v2");
  await user.type(within(dialog).getByLabelText("Slug"), "Upper_Case");
  await user.type(within(dialog).getByLabelText("Spec file path"), "openapi/ledger-v2.yaml");
  await submit(user, dialog, "Add source");
  const slug = within(dialog).getByLabelText("Slug");
  expect(await within(dialog).findByText(/^Use up to 40 lowercase letters/)).toBeInTheDocument();
  expect(slug).toHaveAttribute("aria-invalid", "true");

  await user.clear(slug);
  await user.type(slug, "a".repeat(41));
  await submit(user, dialog, "Add source");
  expect(await within(dialog).findByText(/^Use up to 40 lowercase letters/)).toBeInTheDocument();
  expect(posts).toEqual([]);
});

test("package suffix rule rejects spaces and uppercase", async () => {
  const user = userEvent.setup();
  const { posts } = setup();
  await openPage();

  const dialog = await openAdd(user);
  await fillRepo(user, dialog, LEDGER_BODY);
  await user.type(within(dialog).getByLabelText("Package suffix"), "Ledger Team");
  await submit(user, dialog, "Add source");

  expect(await within(dialog).findByText(/^Use 1 to 30 lowercase letters/)).toBeInTheDocument();
  expect(within(dialog).getByLabelText("Package suffix")).toHaveAttribute("aria-invalid", "true");
  expect(posts).toEqual([]);
});

test("URL that does not start with https:// shows an inline error", async () => {
  const user = userEvent.setup();
  const { posts } = setup({ flags: ["MULTI_SPEC", "SPEC_URL"] });
  await openPage();

  const dialog = await openAdd(user);
  await pickKind(user, dialog, "URL");
  await user.type(within(dialog).getByLabelText("Name"), "Ledger API");
  await user.type(within(dialog).getByLabelText("Slug"), "ledger-api");
  await user.type(within(dialog).getByLabelText("Spec URL"), "http://api.example.test/openapi.yaml");
  await submit(user, dialog, "Add source");

  expect(await within(dialog).findByText("Start the URL with https://.")).toBeInTheDocument();
  expect(within(dialog).getByLabelText("Spec URL")).toHaveAttribute("aria-invalid", "true");
  expect(posts).toEqual([]);
});

test("auth header shows Key set and is never pre-filled on edit", async () => {
  const user = userEvent.setup();
  setup({
    flags: ["MULTI_SPEC", "SPEC_URL"],
    sources: [defaultSource, { ...urlSource, urlAuthHeaderSet: true }, repoSource],
  });
  await openPage();

  const dialog = await openEdit(user, "Billing");
  expect(within(dialog).getByText("Key set")).toBeInTheDocument();
  expect(within(dialog).queryByLabelText("Auth header")).not.toBeInTheDocument();
  expect(dialog.querySelector("input[type=password]")).toBeNull();
  expect(within(dialog).getByRole("button", { name: "Replace" })).toBeInTheDocument();
});

test("a header without a colon shows an inline error and sends nothing", async () => {
  const user = userEvent.setup();
  const { posts } = setup({ flags: ["MULTI_SPEC", "SPEC_URL"] });
  await openPage();

  const dialog = await openAdd(user);
  await pickKind(user, dialog, "URL");
  await user.type(within(dialog).getByLabelText("Name"), "Ledger API");
  await user.type(within(dialog).getByLabelText("Slug"), "ledger-api");
  await user.type(within(dialog).getByLabelText("Spec URL"), "https://api.example.test/openapi.yaml");
  await user.type(within(dialog).getByLabelText("Auth header"), "Authorization Bearer abc");
  await submit(user, dialog, "Add source");

  expect(await within(dialog).findByText(/^Use the form Name: value on one line/)).toBeInTheDocument();
  expect(within(dialog).getByLabelText("Auth header")).toHaveAttribute("aria-invalid", "true");
  expect(posts).toEqual([]);
});

test("an unchanged header on edit sends urlAuthHeader null, and a replaced one sends the full line", async () => {
  const user = userEvent.setup();
  const { patches } = setup({
    flags: ["MULTI_SPEC", "SPEC_URL"],
    sources: [defaultSource, { ...urlSource, urlAuthHeaderSet: true }, repoSource],
  });
  await openPage();

  let dialog = await openEdit(user, "Billing");
  await user.clear(within(dialog).getByLabelText("Name"));
  await user.type(within(dialog).getByLabelText("Name"), "Billing EU");
  await submit(user, dialog, "Save");
  await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
  expect(patches).toEqual([
    {
      sid: "src-billing",
      body: {
        name: "Billing EU",
        packageSuffix: "billing",
        urlAuthHeader: null,
      },
    },
  ]);

  dialog = await openEdit(user, "Billing EU");
  await user.click(within(dialog).getByRole("button", { name: "Replace" }));
  await user.type(within(dialog).getByLabelText("Auth header"), "Authorization: Bearer abc");
  await submit(user, dialog, "Save");
  await waitFor(() => expect(patches).toHaveLength(2));
  expect(patches[1]).toEqual({
    sid: "src-billing",
    body: {
      name: "Billing EU",
      packageSuffix: "billing",
      urlAuthHeader: "Authorization: Bearer abc",
    },
  });
});

test("the URL kind is not offered when SPEC_URL is off", async () => {
  const user = userEvent.setup();
  setup({ flags: ["MULTI_SPEC"] });
  await openPage();

  const dialog = await openAdd(user);
  await user.click(within(dialog).getByRole("combobox", { name: "Kind" }));
  expect(await screen.findByRole("option", { name: "Repository file" })).toBeInTheDocument();
  expect(screen.queryByRole("option", { name: "URL" })).not.toBeInTheDocument();
});

test("the response and the form never display the stored header value", async () => {
  const user = userEvent.setup();
  setup({ flags: ["MULTI_SPEC", "SPEC_URL"] });
  await openPage();

  const dialog = await openAdd(user);
  await pickKind(user, dialog, "URL");
  await user.type(within(dialog).getByLabelText("Name"), "Ledger API");
  await user.type(within(dialog).getByLabelText("Slug"), "ledger-api");
  await user.type(within(dialog).getByLabelText("Spec URL"), "https://api.example.test/openapi.yaml");
  await user.type(within(dialog).getByLabelText("Auth header"), "Authorization: Bearer s3cr3t-token");
  await submit(user, dialog, "Add source");
  await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());

  expect(await screen.findByText("Spec source added")).toBeInTheDocument();
  expect(document.body.innerHTML).not.toContain("s3cr3t-token");
  const reopened = await openEdit(user, "Ledger API");
  expect(within(reopened).getByText("Key set")).toBeInTheDocument();
  expect(document.body.innerHTML).not.toContain("s3cr3t-token");
});

test("editing the default source locks slug and kind", async () => {
  const user = userEvent.setup();
  setup();
  await openPage();

  const dialog = await openEdit(user, "Main spec");
  expect(within(dialog).getByLabelText("Slug")).toBeDisabled();
  expect(within(dialog).getByLabelText("Slug")).toHaveValue("default");
  expect(within(dialog).getByRole("combobox", { name: "Kind" })).toBeDisabled();
});

test("server field errors from a 400 are shown inline on their fields", async () => {
  const user = userEvent.setup();
  setup({
    postAnswer: problem(400, {
      code: "VALIDATION_FAILED",
      detail: "The request is not valid.",
      errors: [{ field: "specPath", message: "specPath must point at a file in the repository" }],
    }),
  });
  await openPage();

  const dialog = await openAdd(user);
  await fillRepo(user, dialog, LEDGER_BODY);
  await submit(user, dialog, "Add source");

  expect(await within(dialog).findByText("specPath must point at a file in the repository")).toBeInTheDocument();
  expect(within(dialog).getByLabelText("Spec file path")).toHaveAttribute("aria-invalid", "true");
  expect(within(dialog).getByLabelText("Name")).toHaveValue("Ledger v2");
});

test("a 409 on create is shown on the slug field", async () => {
  const user = userEvent.setup();
  setup({
    postAnswer: problem(409, { code: "CONFLICT", detail: "slug is already used by a source of this project" }),
  });
  await openPage();

  const dialog = await openAdd(user);
  await fillRepo(user, dialog, LEDGER_BODY);
  await submit(user, dialog, "Add source");

  const slug = within(dialog).getByLabelText("Slug");
  await waitFor(() => expect(slug).toHaveAccessibleDescription("slug is already used by a source of this project"));
  expect(slug).toHaveAttribute("aria-invalid", "true");
  expect(within(dialog).queryByRole("alert")).not.toBeInTheDocument();
  expect(screen.getByRole("dialog", { name: "Add spec source" })).toBeInTheDocument();
});

test("a detail-only 400 is shown in the alert, with the dialog open and the input kept", async () => {
  const user = userEvent.setup();
  const detail = "specPath must be a relative .yaml, .yml or .json file path";
  setup({ postAnswer: problem(400, { code: "VALIDATION_FAILED", detail }) });
  await openPage();

  const dialog = await openAdd(user);
  await fillRepo(user, dialog, LEDGER_BODY);
  await submit(user, dialog, "Add source");

  expect(await within(dialog).findByRole("alert")).toHaveTextContent(detail);
  expect(screen.getByRole("dialog", { name: "Add spec source" })).toBeInTheDocument();
  expect(within(dialog).getByLabelText("Name")).toHaveValue("Ledger v2");
  expect(within(dialog).getByLabelText("Spec file path")).toHaveValue("openapi/ledger-v2.yaml");
});

test("a kind switch neither validates nor sends the other kind's values", async () => {
  const user = userEvent.setup();
  const { posts } = setup({ flags: ["MULTI_SPEC", "SPEC_URL"] });
  await openPage();

  const dialog = await openAdd(user);
  await fillRepo(user, dialog, LEDGER_BODY);
  await pickKind(user, dialog, "URL");
  await user.type(within(dialog).getByLabelText("Spec URL"), "not a url");
  await user.type(within(dialog).getByLabelText("Auth header"), "bad header");
  await pickKind(user, dialog, "Repository file");
  await submit(user, dialog, "Add source");

  await waitFor(() => expect(posts).toEqual([{ name: "Ledger v2", slug: "ledger-v2", kind: "REPO_FILE", specPath: "openapi/ledger-v2.yaml" }]));
  await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
});

test("clearing the suffix on edit sends an empty string", async () => {
  const user = userEvent.setup();
  const { patches } = setup({ flags: ["MULTI_SPEC", "SPEC_URL"] });
  await openPage();

  const dialog = await openEdit(user, "Billing");
  await user.clear(within(dialog).getByLabelText("Package suffix"));
  await submit(user, dialog, "Save");

  await waitFor(() => expect(patches).toHaveLength(1));
  expect(patches[0]).toEqual({
    sid: "src-billing",
    body: { name: "Billing", packageSuffix: "", urlAuthHeader: null },
  });
});

test("an edit of a repository file sends name and suffix, and not the path it kept", async () => {
  const user = userEvent.setup();
  const { patches } = setup();
  await openPage();

  const dialog = await openEdit(user, "Ledger");
  await user.type(within(dialog).getByLabelText("Name"), " EU");
  await submit(user, dialog, "Save");

  await waitFor(() => expect(patches).toHaveLength(1));
  expect(patches[0]).toEqual({
    sid: "src-ledger",
    body: { name: "Ledger EU", packageSuffix: "ledger" },
  });
  await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
});

test("an edit keeps a stored path that the rules would refuse, and does not send it", async () => {
  const user = userEvent.setup();
  const { patches } = setup({ sources: [defaultSource, urlSource, { ...repoSource, specPath: "api/openapi" }] });
  await openPage();

  const dialog = await openEdit(user, "Ledger");
  await user.type(within(dialog).getByLabelText("Name"), " EU");
  await submit(user, dialog, "Save");

  await waitFor(() => expect(patches).toHaveLength(1));
  expect(patches[0]).toEqual({ sid: "src-ledger", body: { name: "Ledger EU", packageSuffix: "ledger" } });
});

test("an edit keeps a stored http:// URL that the rules would refuse, and does not send it", async () => {
  const user = userEvent.setup();
  const devUrl = { ...urlSource, url: "http://dev.example.test/openapi.yaml" };
  const { patches } = setup({ flags: ["MULTI_SPEC", "SPEC_URL"], sources: [defaultSource, devUrl, repoSource] });
  await openPage();

  const dialog = await openEdit(user, "Billing");
  await user.type(within(dialog).getByLabelText("Name"), " EU");
  await submit(user, dialog, "Save");

  await waitFor(() => expect(patches).toHaveLength(1));
  expect(patches[0]).toEqual({ sid: "src-billing", body: { name: "Billing EU", packageSuffix: "billing", urlAuthHeader: null } });
});

test("a changed path is checked again, and a refused one is neither shown as saved nor sent", async () => {
  const user = userEvent.setup();
  const { patches } = setup();
  await openPage();

  const dialog = await openEdit(user, "Ledger");
  await user.clear(within(dialog).getByLabelText("Spec file path"));
  await user.type(within(dialog).getByLabelText("Spec file path"), "openapi/ledger.txt");
  await submit(user, dialog, "Save");

  expect(await within(dialog).findByText("Use a .yaml, .yml or .json file.")).toBeInTheDocument();
  expect(patches).toEqual([]);
});

test("a typed path is sent without the spaces around it", async () => {
  const user = userEvent.setup();
  const { posts } = setup();
  await openPage();

  const dialog = await openAdd(user);
  await fillRepo(user, dialog, { name: "Trimmed", slug: "trimmed", specPath: " openapi/x.yaml " });
  await submit(user, dialog, "Add source");

  await waitFor(() => expect(posts).toHaveLength(1));
  expect(posts[0]).toEqual({ name: "Trimmed", slug: "trimmed", kind: "REPO_FILE", specPath: "openapi/x.yaml" });
});

test("submit posts CreateSpecSourceRequest, closes on 201 after the list refreshes, and says so", async () => {
  const user = userEvent.setup();
  const { posts } = setup();
  await openPage();

  const dialog = await openAdd(user);
  await fillRepo(user, dialog, LEDGER_BODY);
  await submit(user, dialog, "Add source");

  expect(await screen.findByText("Spec source added")).toBeInTheDocument();
  expect(posts).toEqual([{ name: "Ledger v2", slug: "ledger-v2", kind: "REPO_FILE", specPath: "openapi/ledger-v2.yaml" }]);
  await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
  const table = screen.getByRole("region", { name: "Spec sources list" });
  expect(within(table).getByRole("row", { name: /Ledger v2/ })).toBeInTheDocument();
});

test("a saved edit says Spec source saved", async () => {
  const user = userEvent.setup();
  setup();
  await openPage();

  const dialog = await openEdit(user, "Ledger");
  await submit(user, dialog, "Save");
  expect(await screen.findByText("Spec source saved")).toBeInTheDocument();
});

test("the submit button is linked to the form and a second click while saving sends nothing more", async () => {
  const user = userEvent.setup();
  const { posts, release } = setup({ holdPost: true });
  await openPage();

  const dialog = await openAdd(user);
  await fillRepo(user, dialog, LEDGER_BODY);
  const button = within(dialog).getByRole("button", { name: "Add source" });
  const form = dialog.querySelector("form");
  expect(form).not.toBeNull();
  expect(button).toHaveAttribute("form", form?.id);

  await user.click(button);
  await user.click(button);
  await waitFor(() => expect(posts).toHaveLength(1));
  expect(within(dialog).getByRole("button", { name: "Add source" })).toHaveAttribute("aria-busy", "true");
  await user.keyboard("{Escape}");
  expect(screen.getByRole("dialog", { name: "Add spec source" })).toBeInTheDocument();

  release();
  await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
  expect(posts).toHaveLength(1);
});

test("reopening the dialog starts fresh", async () => {
  const user = userEvent.setup();
  setup({
    postAnswer: problem(400, { code: "VALIDATION_FAILED", detail: "Not accepted." }),
  });
  await openPage();

  let dialog = await openAdd(user);
  await fillRepo(user, dialog, LEDGER_BODY);
  await submit(user, dialog, "Add source");
  expect(await within(dialog).findByRole("alert")).toHaveTextContent("Not accepted.");
  await user.click(within(dialog).getByRole("button", { name: "Cancel" }));
  await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());

  dialog = await openAdd(user);
  expect(within(dialog).getByLabelText("Name")).toHaveValue("");
  expect(within(dialog).getByLabelText("Slug")).toHaveValue("");
  expect(within(dialog).getByLabelText("Spec file path")).toHaveValue("");
  expect(within(dialog).queryByRole("alert")).not.toBeInTheDocument();
});

test("focus returns to the Edit button that opened the dialog", async () => {
  const user = userEvent.setup();
  setup();
  await openPage();

  const dialog = await openEdit(user, "Ledger");
  await user.click(within(dialog).getByRole("button", { name: "Cancel" }));
  await waitFor(() => expect(screen.getByRole("button", { name: "Edit Ledger" })).toHaveFocus());
});

test("focus returns to the Add button after Escape", async () => {
  const user = userEvent.setup();
  setup();
  await openPage();

  await openAdd(user);
  await user.keyboard("{Escape}");
  await waitFor(() => expect(screen.getByRole("button", { name: "Add source" })).toHaveFocus());
});

test("when the opener row is gone after the save, focus returns to the Add button", async () => {
  const user = userEvent.setup();
  setup();
  await openPage();

  const dialog = await openEdit(user, "Ledger");
  // The refreshed list no longer has Ledger, so its Edit button is gone when the dialog closes.
  server.use(http.get(LIST, () => HttpResponse.json([defaultSource, urlSource])));
  await submit(user, dialog, "Save");
  await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
  expect(screen.getByRole("button", { name: "Add source" })).toHaveFocus();
});

test("a later submit that fails client validation clears the server alert", async () => {
  const user = userEvent.setup();
  setup({ postAnswer: problem(400, { code: "VALIDATION_FAILED", detail: "Not accepted." }) });
  await openPage();

  const dialog = await openAdd(user);
  await fillRepo(user, dialog, LEDGER_BODY);
  await submit(user, dialog, "Add source");
  expect(await within(dialog).findByRole("alert")).toHaveTextContent("Not accepted.");

  await user.clear(within(dialog).getByLabelText("Spec file path"));
  await submit(user, dialog, "Add source");
  expect(await within(dialog).findByText("Enter the path to the spec file.")).toBeInTheDocument();
  expect(within(dialog).queryByRole("alert")).not.toBeInTheDocument();
});

test("after a save and close, no mutation in the query client's cache holds the header value", async () => {
  const user = userEvent.setup();
  setup({ flags: ["MULTI_SPEC", "SPEC_URL"] });
  const router = renderRoute(PAGE);
  await screen.findByRole("region", { name: "Spec sources list" });

  const dialog = await openAdd(user);
  await pickKind(user, dialog, "URL");
  await user.type(within(dialog).getByLabelText("Name"), "Ledger API");
  await user.type(within(dialog).getByLabelText("Slug"), "ledger-api");
  await user.type(within(dialog).getByLabelText("Spec URL"), "https://api.example.test/openapi.yaml");
  await user.type(within(dialog).getByLabelText("Auth header"), "Authorization: Bearer s3cr3t-value");
  await submit(user, dialog, "Add source");
  expect(await screen.findByText("Spec source added")).toBeInTheDocument();
  await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());

  const { queryClient } = router.options.context;
  const held = queryClient.getMutationCache().getAll().map((mutation) => JSON.stringify(mutation.state.variables ?? null));
  expect(held.join("\n")).not.toContain("s3cr3t-value");
});
