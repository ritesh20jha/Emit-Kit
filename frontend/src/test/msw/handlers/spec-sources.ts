import { http, HttpResponse } from "msw";
import type { components } from "@/lib/api/generated/schema";
import { defaultMe } from "./me";

type SpecSource = components["schemas"]["SpecSourceView"];

/** The project's default source, a repository file. Every project has one. */
export const defaultSource: SpecSource = {
  id: "src-default",
  name: "Main spec",
  slug: "default",
  kind: "REPO_FILE",
  isDefault: true,
  lastFetch: null,
  url: null,
  specPath: "openapi/billing.yaml",
  packageSuffix: null,
  urlAuthHeaderSet: false,
  projectId: "p1",
  createdAt: "2026-11-01T10:00:00Z",
};

/** A second source fetched from a URL, so the editor is read-only for it. */
export const urlSource: SpecSource = {
  id: "src-billing",
  name: "Billing",
  slug: "billing",
  kind: "URL",
  isDefault: false,
  lastFetch: { status: "SUCCESS", at: "2026-11-09T08:00:00Z", runId: "r3" },
  url: "https://api.example.test/openapi.yaml",
  specPath: null,
  packageSuffix: "billing",
  urlAuthHeaderSet: false,
  projectId: "p1",
  createdAt: "2026-11-02T10:00:00Z",
};

/** A third source in the repository, so a switch between two non-default sources is possible. */
export const repoSource: SpecSource = {
  id: "src-ledger",
  name: "Ledger",
  slug: "ledger",
  kind: "REPO_FILE",
  isDefault: false,
  lastFetch: null,
  url: null,
  specPath: "openapi/ledger.yaml",
  packageSuffix: "ledger",
  urlAuthHeaderSet: false,
  projectId: "p1",
  createdAt: "2026-11-03T10:00:00Z",
};

/** The source list, default first. Only the default source by default. */
export const specSourcesHandler = http.get("/api/v1/projects/:id/spec-sources", () =>
  HttpResponse.json([defaultSource]),
);

/**
 * MULTI_SPEC on for org1, the three sources listed, and the user's role in org1. One set of handlers, because a later
 * /me override would replace the flag.
 */
export function multiSpecHandlers(role: components["schemas"]["Role"] = "ADMIN") {
  return [
    http.get("/api/v1/me", ({ request }) => {
      const orgId = new URL(request.url).searchParams.get("orgId");
      const orgs = defaultMe.orgs.map((org) => ({ ...org, role }));
      return HttpResponse.json({ ...defaultMe, orgs, features: orgId === "org1" ? ["MULTI_SPEC"] : [] });
    }),
    http.get("/api/v1/projects/:id/spec-sources", () => HttpResponse.json([defaultSource, urlSource, repoSource])),
  ];
}
