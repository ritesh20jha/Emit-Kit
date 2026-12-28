import { EditorView } from "@codemirror/view";
import { act, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { afterEach, beforeEach, expect, test } from "vitest";
import { specHandlers } from "@/test/msw/handlers/spec";
import { defaultMe } from "@/test/msw/handlers/me";
import { projectHandlers } from "@/test/msw/handlers/projects";
import { defaultSource, multiSpecHandlers, repoSource, urlSource } from "@/test/msw/handlers/spec-sources";
import { qk } from "@/lib/api/queryKeys";
import { server } from "@/test/msw/server";
import { renderRoute, stubViewport } from "@/test/renderRoute";
import { parseSourceSearch, selectedSourceSlug, withSource } from "./source-param";

const LIST = "/api/v1/projects/:id/spec-sources";
const ALL = [defaultSource, urlSource, repoSource];

// jsdom lacks the pointer-capture and scroll APIs that Radix Select calls when it opens.
Element.prototype.hasPointerCapture = () => false;
Element.prototype.releasePointerCapture = () => {};
Element.prototype.scrollIntoView = () => {};

/** Every request the test makes, so a test can check the query strings that went over the wire. */
let requested: string[] = [];
/** Set when the source list has answered, so a test can wait for it instead of guessing a delay. */
let listServed = false;

beforeEach(() => {
  stubViewport();
  requested = [];
  listServed = false;
  server.use(...projectHandlers, ...specHandlers);
  server.events.on("request:start", ({ request }) => requested.push(request.url));
});

afterEach(() => {
  server.events.removeAllListeners();
});

/** Serves the source list and the flags. `features` are the flags on for org1 (MULTI_SPEC by default). */
function serveSources(sources = ALL, features = ["MULTI_SPEC"]) {
  server.use(
    http.get("/api/v1/me", ({ request }) => {
      const orgId = new URL(request.url).searchParams.get("orgId");
      return HttpResponse.json({ ...defaultMe, features: orgId === "org1" ? features : [] });
    }),
    http.get(LIST, () => {
      listServed = true;
      return HttpResponse.json(sources);
    }),
  );
}

/** Lets the list request finish and React paint its result. */
async function settleList() {
  await waitFor(() => expect(listServed).toBe(true));
  await act(() => new Promise((resolve) => setTimeout(resolve, 0)));
}

/** The specSource of each spec request, in order. Null is a request with no source, the default. */
function specSources(): (string | null)[] {
  return requested
    .map((url) => new URL(url))
    .filter((url) => url.pathname === "/api/v1/projects/p1/spec")
    .map((url) => url.searchParams.get("specSource"));
}

/** Adds a line at the end of the editor, through the view's dispatch, the same path as typing. */
async function editAtEnd(text: string) {
  await waitFor(() => expect(document.querySelector(".cm-content")).not.toBeNull());
  const view = EditorView.findFromDOM(document.querySelector<HTMLElement>(".cm-editor") as HTMLElement);
  if (!view) throw new Error("editor view not found");
  act(() => view.dispatch({ changes: { from: view.state.doc.length, insert: text } }));
}

/** The editor's whole text. */
function editorText() {
  const dom = document.querySelector<HTMLElement>(".cm-editor");
  return dom && EditorView.findFromDOM(dom)?.state.doc.toString();
}

/** Refetches the active queries under a key, the way a background refresh does, and waits for the result. */
async function refetch(router: ReturnType<typeof renderRoute>, queryKey: readonly unknown[]) {
  await act(() => router.options.context.queryClient.invalidateQueries({ queryKey }));
}

/** The query string of the current URL as a plain object. */
function params(router: { state: { location: { href: string } } }) {
  return Object.fromEntries(new URL(router.state.location.href, "http://app.test").searchParams);
}

test("switcher is hidden when the project has one source", async () => {
  serveSources([defaultSource]);
  renderRoute("/projects/p1");

  await settleList();
  expect(screen.queryByRole("combobox", { name: "Spec source" })).not.toBeInTheDocument();
});

test("switcher is hidden when MULTI_SPEC is off, even if the list had more than one source", async () => {
  serveSources(ALL, []);
  renderRoute("/projects/p1?source=billing");

  await screen.findByRole("link", { name: "Editor" });
  await act(() => new Promise((resolve) => setTimeout(resolve, 0)));
  expect(screen.queryByRole("combobox", { name: "Spec source" })).not.toBeInTheDocument();
  expect(requested.some((url) => url.includes("/spec-sources"))).toBe(false);
});

test(
  "with MULTI_SPEC off every spec, runs and versions request is byte for byte the v1 request (no specSource param)",
  async () => {
    serveSources(ALL, []);
    const router = renderRoute("/projects/p1/editor?source=billing");

    for (const [path, endpoint] of [
      ["/projects/p1/editor?source=billing", "/spec"],
      ["/projects/p1/diff?source=billing", "/spec/diff"],
      ["/projects/p1/runs?source=billing", "/runs"],
      ["/projects/p1/versions?source=billing", "/versions"],
    ] as const) {
      await act(() => router.navigate({ href: path }));
      await waitFor(() => expect(requested.some((url) => url.includes(endpoint))).toBe(true));
    }

    const versionRequests = requested.filter((url) => /\/projects\/p1\/(spec|runs|versions)/.test(url));
    expect(versionRequests.length).toBeGreaterThan(0);
    for (const url of versionRequests) expect(new URL(url).searchParams.has("specSource")).toBe(false);
    expect(requested.some((url) => url.includes("/spec-sources"))).toBe(false);
  },
);

test("selecting a source writes ?source=slug and keeps the other params", async () => {
  const user = userEvent.setup();
  serveSources();
  const router = renderRoute("/projects/p1/runs?status=FAILED&cursor=c2");

  await user.click(await screen.findByRole("combobox", { name: "Spec source" }));
  await user.click(await screen.findByRole("option", { name: "Ledger" }));

  await waitFor(() => expect(params(router)).toEqual({ status: "FAILED", source: "ledger" }));
  expect(router.state.location.pathname).toBe("/projects/p1/runs");
});

test("default source is written without ?source", async () => {
  const user = userEvent.setup();
  serveSources();
  const router = renderRoute("/projects/p1/runs?source=ledger&status=FAILED");

  await user.click(await screen.findByRole("combobox", { name: "Spec source" }));
  await user.click(await screen.findByRole("option", { name: "Main spec" }));

  await waitFor(() => expect(params(router)).toEqual({ status: "FAILED" }));
  expect(router.state.location.pathname).toBe("/projects/p1/runs");
});

test("unknown slug in the URL falls back to default", async () => {
  serveSources();
  const router = renderRoute("/projects/p1/editor?source=nope");

  await waitFor(() => expect(params(router)).toEqual({}));
  expect(router.state.location.pathname).toBe("/projects/p1/editor");
  expect(await screen.findByRole("combobox", { name: "Spec source" })).toHaveTextContent("Main spec");
});

test("switcher shows a loading placeholder until the list answers", async () => {
  let release = () => {};
  const gate = new Promise<void>((resolve) => {
    release = resolve;
  });
  server.use(
    http.get("/api/v1/me", () => HttpResponse.json({ ...defaultMe, features: ["MULTI_SPEC"] })),
    http.get(LIST, async () => {
      await gate;
      return HttpResponse.json(ALL);
    }),
  );
  renderRoute("/projects/p1");

  expect(await screen.findByText("Loading the spec sources…")).toBeInTheDocument();
  release();
  expect(await screen.findByRole("combobox", { name: "Spec source" })).toBeInTheDocument();
  expect(screen.queryByText("Loading the spec sources…")).not.toBeInTheDocument();
});

test("switcher shows nothing when the list is empty", async () => {
  serveSources([]);
  renderRoute("/projects/p1");

  await settleList();
  expect(screen.queryByRole("combobox", { name: "Spec source" })).not.toBeInTheDocument();
  expect(screen.queryByRole("alert")).not.toBeInTheDocument();
});

test("switcher shows an error with Retry, then the list once a retry succeeds", async () => {
  const user = userEvent.setup();
  server.use(
    http.get("/api/v1/me", () => HttpResponse.json({ ...defaultMe, features: ["MULTI_SPEC"] })),
    http.get(LIST, () => HttpResponse.json({ detail: "boom" }, { status: 500 })),
  );
  renderRoute("/projects/p1");

  expect(await screen.findByRole("alert")).toHaveTextContent("Spec sources could not be loaded.");
  serveSources();
  await user.click(screen.getByRole("button", { name: "Retry" }));
  expect(await screen.findByRole("combobox", { name: "Spec source" })).toBeInTheDocument();
});

test("tab links keep ?source= across Editor, Diff, Runs and Versions", async () => {
  serveSources();
  renderRoute("/projects/p1?source=billing");

  for (const name of ["Editor", "Diff", "Runs", "Versions"]) {
    const link = await screen.findByRole("link", { name });
    expect(new URL(link.getAttribute("href") ?? "", "http://app.test").searchParams.get("source")).toBe("billing");
  }
});

test("a non-default slug in the URL keeps spec queries and Save off until the sources list has loaded", async () => {
  let release = () => {};
  const gate = new Promise<void>((resolve) => {
    release = resolve;
  });
  server.use(
    http.get(LIST, async () => {
      await gate;
      return HttpResponse.json(ALL);
    }),
    ...multiSpecHandlers(),
  );
  renderRoute("/projects/p1/editor?source=ledger");

  await waitFor(() => expect(requested.some((url) => url.includes("/spec-sources"))).toBe(true));
  expect(specSources()).toEqual([]);
  expect(screen.queryByRole("button", { name: "Save" })).not.toBeInTheDocument();

  release();
  expect(await screen.findByRole("button", { name: "Save" })).toBeInTheDocument();
  expect(specSources()).toEqual(["src-ledger"]);
});

test("a failed sources list with a non-default slug shows an error, not the default source", async () => {
  server.use(http.get(LIST, () => HttpResponse.json({ detail: "boom" }, { status: 500 })), ...multiSpecHandlers());
  const router = renderRoute("/projects/p1/editor?source=ledger");

  await waitFor(() => expect(requested.some((url) => url.includes("/spec-sources"))).toBe(true));
  // The page's own error, not only the header's alert.
  expect(await screen.findByText("boom")).toBeInTheDocument();
  expect(document.querySelector(".cm-editor")).toBeNull();
  expect(specSources()).toEqual([]);
  expect(router.state.location.search).toEqual({ source: "ledger" });
});

test("a failed flag request with a non-default slug shows an error, not the default source", async () => {
  server.use(
    http.get("/api/v1/me", ({ request }) =>
      new URL(request.url).searchParams.get("orgId") === "org1"
        ? HttpResponse.json({ detail: "boom" }, { status: 500 })
        : HttpResponse.json(defaultMe),
    ),
  );
  renderRoute("/projects/p1/editor?source=ledger");

  await waitFor(() => expect(requested.some((url) => url.includes("/me?orgId=org1"))).toBe(true));
  expect(await screen.findByText("boom")).toBeInTheDocument();
  expect(document.querySelector(".cm-editor")).toBeNull();
  expect(specSources()).toEqual([]);
  expect(requested.some((url) => url.includes("/spec-sources"))).toBe(false);
});

test("switching source with unsaved edits asks first", async () => {
  const user = userEvent.setup();
  serveSources();
  const router = renderRoute("/projects/p1/editor");
  await editAtEnd("\n# draft");

  await user.click(await screen.findByRole("combobox", { name: "Spec source" }));
  await user.click(await screen.findByRole("option", { name: "Ledger" }));
  const dialog = await screen.findByRole("dialog", { name: "Leave with unsaved changes?" });
  expect(router.state.location.search).toEqual({});

  await user.click(within(dialog).getByRole("button", { name: "Keep editing" }));
  await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
  expect(router.state.location.search).toEqual({});
  expect(editorText()).toContain("# draft");
  expect(screen.getByRole("combobox", { name: "Spec source" })).toHaveTextContent("Main spec");

  await user.click(await screen.findByRole("combobox", { name: "Spec source" }));
  await user.click(await screen.findByRole("option", { name: "Ledger" }));
  await user.click(within(await screen.findByRole("dialog", { name: "Leave with unsaved changes?" })).getByRole("button", { name: "Discard changes" }));

  await waitFor(() => expect(router.state.location.search).toEqual({ source: "ledger" }));
  expect(router.state.location.pathname).toBe("/projects/p1/editor");
});

test("a background refetch that drops ?source=ledger keeps the dirty editor and asks before leaving", async () => {
  const user = userEvent.setup();
  serveSources();
  const router = renderRoute("/projects/p1/editor?source=ledger");
  await editAtEnd("\n# draft");

  server.use(http.get(LIST, () => HttpResponse.json([defaultSource, urlSource])));
  await refetch(router, qk.projects.specSources("p1"));

  const dialog = await screen.findByRole("dialog", { name: "Leave with unsaved changes?" });
  expect(editorText()).toContain("# draft");
  await user.click(within(dialog).getByRole("button", { name: "Keep editing" }));
  await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
  expect(editorText()).toContain("# draft");
  expect(params(router)).toEqual({ source: "ledger" });
});

test("a background refetch that turns MULTI_SPEC off keeps the dirty ledger editor, not the default spec", async () => {
  serveSources();
  const router = renderRoute("/projects/p1/editor?source=ledger");
  await editAtEnd("\n# draft");

  server.use(http.get("/api/v1/me", () => HttpResponse.json({ ...defaultMe, features: [] })));
  await refetch(router, qk.features("org1"));
  await act(() => new Promise((resolve) => setTimeout(resolve, 0)));

  expect(editorText()).toContain("# draft");
  expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
  expect(specSources()).not.toContain(null);
});

test("MULTI_SPEC turning on under a stray ?source=ledger moves the page to ledger's spec", async () => {
  serveSources(ALL, []);
  const router = renderRoute("/projects/p1/editor?source=ledger");
  await waitFor(() => expect(specSources()).toEqual([null]));

  server.use(
    http.get("/api/v1/me", ({ request }) => {
      const orgId = new URL(request.url).searchParams.get("orgId");
      return HttpResponse.json({ ...defaultMe, features: orgId === "org1" ? ["MULTI_SPEC"] : [] });
    }),
  );
  await refetch(router, qk.features("org1"));

  await waitFor(() => expect(specSources().at(-1)).toBe("src-ledger"));
});

test("a URL source with no fetched spec offers Run", async () => {
  server.use(
    http.get("/api/v1/projects/:id/spec", () => HttpResponse.json({ code: "SPEC_NOT_FOUND", title: "Not found", status: 404 }, { status: 404 })),
    ...multiSpecHandlers(),
  );
  renderRoute("/projects/p1/editor?source=billing");

  expect(await screen.findByRole("heading", { name: "Nothing fetched yet" })).toBeInTheDocument();
  expect(await screen.findByRole("button", { name: "Run" })).toBeInTheDocument();
  expect(specSources()).toEqual(["src-billing"]);
});

test("a viewer sees no Run button on a URL source", async () => {
  server.use(...multiSpecHandlers("VIEWER"));
  renderRoute("/projects/p1/editor?source=billing");

  expect(await screen.findByRole("heading", { name: "acme/billing-api" })).toBeInTheDocument();
  expect(await screen.findByText(`This spec is fetched from ${urlSource.url}`)).toBeInTheDocument();
  expect(screen.queryByRole("button", { name: "Run" })).not.toBeInTheDocument();
});

test("parseSourceSearch keeps a valid slug, drops an invalid one and reads numbers as text", () => {
  expect(parseSourceSearch({ source: "billing" })).toEqual({ source: "billing" });
  expect(parseSourceSearch({ source: "Bad Slug!" })).toEqual({ source: undefined });
  expect(parseSourceSearch({ source: 2024 })).toEqual({ source: "2024" });
  expect(parseSourceSearch({ source: true })).toEqual({ source: "true" });
  expect(parseSourceSearch({ source: false })).toEqual({ source: "false" });
  expect(parseSourceSearch({ source: null })).toEqual({ source: undefined });
  expect(parseSourceSearch({ source: ["billing"] })).toEqual({ source: undefined });
  expect(parseSourceSearch({ source: { slug: "billing" } })).toEqual({ source: undefined });
  expect(parseSourceSearch({ source: "a".repeat(40) })).toEqual({ source: "a".repeat(40) });
  expect(parseSourceSearch({ source: "a".repeat(41) })).toEqual({ source: undefined });
  // The key is always there, so the router replaces an invalid value in the URL.
  expect(Object.keys(parseSourceSearch({}))).toEqual(["source"]);
});

test("selectedSourceSlug defaults, and withSource leaves ?source out for the default source", () => {
  expect(selectedSourceSlug({})).toBe("default");
  expect(selectedSourceSlug({ source: "billing" })).toBe("billing");
  expect(withSource("/projects/p1/runs", "default")).toEqual({ to: "/projects/p1/runs", search: {} });
  expect(withSource("/projects/p1/runs", "billing")).toEqual({
    to: "/projects/p1/runs",
    search: { source: "billing" },
  });
});

test.each(["/projects/p1/runs?source=ledger", "/projects/p1/versions?source=ledger"])(
  "%s sends no list request while the sources list is loading, then the selected source",
  async (path) => {
    let release = () => {};
    const gate = new Promise<void>((resolve) => {
      release = resolve;
    });
    server.use(
      http.get(LIST, async () => {
        await gate;
        return HttpResponse.json(ALL);
      }),
      ...multiSpecHandlers(),
    );
    renderRoute(path);
    const listRequests = () => requested.filter((url) => /\/api\/v1\/projects\/p1\/(runs|versions)(\?|$)/.test(url));

    await waitFor(() => expect(requested.some((url) => url.includes("/spec-sources"))).toBe(true));
    expect(listRequests()).toEqual([]);

    release();
    await waitFor(() => expect(listRequests().map((url) => new URL(url).searchParams.get("specSource"))).toEqual(["src-ledger"]));
  },
);
