import { act, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { afterEach, beforeEach, expect, test } from "vitest";
import { specHandlers } from "@/test/msw/handlers/spec";
import { projectHandlers } from "@/test/msw/handlers/projects";
import { defaultMe } from "@/test/msw/handlers/me";
import { defaultSource, repoSource, urlSource } from "@/test/msw/handlers/spec-sources";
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

test("parseSourceSearch keeps a valid slug, drops an invalid one and reads numbers as text", () => {
  expect(parseSourceSearch({ source: "billing" })).toEqual({ source: "billing" });
  expect(parseSourceSearch({ source: "Bad Slug!" })).toEqual({ source: undefined });
  expect(parseSourceSearch({ source: 2024 })).toEqual({ source: "2024" });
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
